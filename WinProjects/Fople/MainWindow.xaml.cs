using System.Collections.Concurrent;
using System.IO;
using System.Runtime;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace Fople;

public partial class MainWindow : Window
{
    // 화면 조절값 (숫자만 바꾸면 느낌이 달라진다)
    const double BgAlpha = 0.32;          // 흐린 뒷배경 진하기
    const double FrontAlpha = 0.42;       // 목록이 보일 때 가운데 커버 진하기
    const double ClearFrontAlpha = 0.95;  // 목록이 숨겨졌을 때 가운데 커버 진하기
    const double ScrimAlpha = 0.22;
    const double ClearScrimAlpha = 0.05;

    readonly Settings st = Settings.Load();
    readonly Selection sel;
    readonly ConcurrentDictionary<string, TagInfo> tags = Library.LoadTags();
    readonly HashSet<string> collapsed;
    readonly HashSet<string> excludedTracks;
    readonly MediaPlayer player = new();
    readonly DispatcherTimer ui = new() { Interval = TimeSpan.FromMilliseconds(250) };

    // 음량 맞춤: 곡마다 보정 배율(curGain)을 곱해서 실제 볼륨을 정한다
    double curGain = 1, wantGain = 1, sleepFade = 1;
    DateTime? sleepEndUtc;
    readonly DispatcherTimer rampTimer = new() { Interval = TimeSpan.FromMilliseconds(30) };
    readonly List<Track> loudQueue = new();
    readonly HashSet<string> loudQueued = new(StringComparer.OrdinalIgnoreCase);
    readonly AutoResetEvent loudSignal = new(false);
    Thread? loudThread;

    void ApplyVolume() => player.Volume = VolBar.Value * curGain * sleepFade;

    public int SavedSleepMinutes => Math.Clamp(st.SleepMinutes, 1, 23 * 60 + 59);
    public bool IsSleepTimerActive => sleepEndUtc.HasValue;

    public void StartSleepTimer(int minutes)
    {
        minutes = Math.Clamp(minutes, 1, 23 * 60 + 59);
        st.SleepMinutes = minutes;
        st.Save();
        sleepEndUtc = DateTime.UtcNow.AddMinutes(minutes);
        sleepFade = 1;
        ApplyVolume();
        UpdateSleepUi();
    }

    public void CancelSleepTimer()
    {
        sleepEndUtc = null;
        sleepFade = 1;
        ApplyVolume();
        UpdateSleepUi();
    }

    public void ExtendSleepTimer(int addMinutes)
    {
        if (!sleepEndUtc.HasValue) return;
        sleepEndUtc = sleepEndUtc.Value.AddMinutes(addMinutes);
        sleepFade = 1;
        ApplyVolume();
        UpdateSleepUi();
    }

    void UpdateSleepUi()
    {
        if (sleepEndUtc == null)
        {
            SleepText.Visibility = Visibility.Collapsed;
            SleepGlyph.Foreground = Dim;
            return;
        }
        int rem = Math.Max(0, (int)Math.Ceiling((sleepEndUtc.Value - DateTime.UtcNow).TotalSeconds));
        int h = rem / 3600, m = (rem % 3600) / 60, s = rem % 60;
        SleepText.Text = h > 0 ? $"{h}:{m:00}:{s:00}" : $"{m}:{s:00}";
        SleepText.Visibility = Visibility.Visible;
        SleepGlyph.Foreground = Green;
    }

    void Sleep_Click(object sender, RoutedEventArgs e) => SleepTimerWindow.Show(this, this);

    /// <summary>새 곡이 시작될 때 그 곡의 보정값을 적용한다. 아직 분석 전이면 부드러운 임시값으로 시작해서 분석이 끝나면 맞춘다.</summary>
    void SetGainFor(Track t)
    {
        if (!st.Normalize) { wantGain = curGain = 1; ApplyVolume(); return; }
        var g = Loudness.GainFor(t);
        if (g.HasValue) { wantGain = curGain = g.Value; ApplyVolume(); return; }
        wantGain = curGain = 0.78;
        ApplyVolume();
        EnqueueLoud(new[] { t }, urgent: true);
    }

    /// <summary>다음 재생 예정 1~2곡을 미리 우선 분석해 곡 전환 시 볼륨 튐을 줄인다.</summary>
    void EnqueueLookahead()
    {
        if (!st.Normalize || order.Count == 0 || pos < 0) return;
        var nexts = new List<Track>(2);
        for (int offset = 1; offset <= 2; offset++)
        {
            int idx = pos + offset;
            if (idx >= order.Count) break;
            if (!Loudness.Has(order[idx])) nexts.Add(order[idx]);
        }
        if (nexts.Count > 0) EnqueueLoud(nexts, urgent: true);
    }

    void RampGain()
    {
        if (Math.Abs(wantGain - curGain) < 0.004) { curGain = wantGain; rampTimer.Stop(); }
        else curGain += (wantGain - curGain) * 0.2;
        ApplyVolume();
    }

    void EnqueueLoud(IEnumerable<Track> list, bool urgent = false)
    {
        if (!st.Normalize) return;
        lock (loudQueue)
        {
            foreach (var t in list)
            {
                if (Loudness.Has(t)) continue;
                if (urgent) { loudQueue.RemoveAll(x => x.FilePath == t.FilePath); loudQueue.Insert(0, t); }
                else if (loudQueued.Add(t.FilePath)) loudQueue.Add(t);
            }
        }
        if (loudThread == null)
        {
            loudThread = new Thread(LoudWorker) { IsBackground = true, Priority = ThreadPriority.BelowNormal, Name = "loudness" };
            loudThread.Start();
        }
        loudSignal.Set();
    }

    void LoudWorker()
    {
        int done = 0;
        while (true)
        {
            Track? t = null;
            lock (loudQueue)
            {
                if (st.Normalize && loudQueue.Count > 0)
                {
                    t = loudQueue[0];
                    loudQueue.RemoveAt(0);
                    loudQueued.Remove(t.FilePath);
                }
            }
            if (t == null)
            {
                if (done > 0) { Loudness.Save(); done = 0; }
                loudSignal.WaitOne();
                continue;
            }
            if (Loudness.Has(t)) continue;
            double g = Loudness.Analyze(t);
            if (++done % 25 == 0) Loudness.Save();
            var path = t.FilePath;
            Dispatcher.BeginInvoke(() =>
            {
                if (current != null && Same(current.FilePath, path) && st.Normalize)
                {
                    wantGain = g;
                    rampTimer.Start();
                }
            });
        }
    }

    System.Windows.Forms.ToolStripMenuItem? normItem;   // 트레이 메뉴의 '음량 맞춤' 항목

    /// <summary>설정 창이 읽는 현재 값.</summary>
    public bool NormalizeOn => st.Normalize;
    public bool SortByDateOn => st.SortByDate;
    public bool ShowHeadersOn => st.ShowHeaders;

    public static string AppVersion
    {
        get
        {
            var v = System.Reflection.Assembly.GetExecutingAssembly().GetName().Version;
            return v == null ? "1.0.0" : $"{v.Major}.{v.Minor}.{v.Build}";
        }
    }

    public void SetSortByDate(bool on)
    {
        if (st.SortByDate == on) return;
        st.SortByDate = on;
        st.Save();
        ApplySelection(false);
    }

    public void SetShowHeaders(bool on)
    {
        if (st.ShowHeaders == on) return;
        st.ShowHeaders = on;
        st.Save();
        RebuildRows();
    }

    void Settings_Click(object sender, RoutedEventArgs e) => SettingsWindow.Show(this, this);

    public void SetNormalize(bool on)
    {
        // 트레이 메뉴와 폴더 창이 같은 값을 보이도록, 트레이 표시가 다르면 먼저 맞춘다(바뀌면 이 함수가 다시 불린다)
        if (normItem != null && normItem.Checked != on) { normItem.Checked = on; return; }
        st.Normalize = on;
        st.Save();
        if (!on) { wantGain = 1; rampTimer.Start(); return; }
        if (current != null)
        {
            var g = Loudness.GainFor(current);
            if (g.HasValue) { wantGain = g.Value; rampTimer.Start(); }
            else EnqueueLoud(new[] { current }, urgent: true);
        }
        EnqueueLoud(playable);
    }
    readonly DispatcherTimer scanTimer = new() { Interval = TimeSpan.FromSeconds(5) };
    static readonly Random rng = new();
    static readonly SolidColorBrush Green = new(Color.FromRgb(0x7C, 0xF2, 0x9A));
    static readonly SolidColorBrush Dim = new(Color.FromArgb(0x66, 0xE8, 0xF0, 0xE8));

    List<Track> scanned = new();   // 선택한 폴더 전체를 훑은 결과
    List<Track> all = new();       // 그중 켜 둔 폴더의 곡 (화면에 보이는 목록, 제외된 곡 포함)
    List<Track> playable = new();  // all 중 제외되지 않은 곡 (실제 재생 대상)
    List<Track> order = new();   // po.Order를 Track으로 바꾼 보기용 사본
    int pos = -1;
    readonly PlayOrder po = new();
    Dictionary<string, Track> byPath = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>PlayOrder의 상태를 화면용 order/pos에 반영한다.</summary>
    void SyncOrder()
    {
        order = po.Order.Where(byPath.ContainsKey).Select(p => byPath[p]).ToList();
        pos = po.Pos;
    }

    void SaveOrder() => OrderStore.Save(st.Shuffle, po.Played, st.Shuffle ? po.Order : null);
    Track? current;
    bool isPlaying, listOpen, dragging, scanning, hasCover;
    double pendingSeek;
    int failCount;
    string lastSig = "";
    DateTime lastSave = DateTime.MinValue;
    CancellationTokenSource? tagCts;
    double durationSec;

    static bool Same(string a, string? b) => string.Equals(a, b, StringComparison.OrdinalIgnoreCase);

    /// <summary>폴더 창에서 쓰는 선택 상태.</summary>
    public Selection Sel => sel;

    public MainWindow()
    {
        InitializeComponent();
        Title = AppInfo.Name;
        AppTitle.Text = AppInfo.Name;
        st.Folders = st.Folders.Select(Library.NormRoot).Distinct(StringComparer.OrdinalIgnoreCase).ToList();
        sel = new Selection(st);
        collapsed = new HashSet<string>(st.Collapsed, StringComparer.OrdinalIgnoreCase);
        excludedTracks = new HashSet<string>(st.ExcludedTracks, StringComparer.OrdinalIgnoreCase);

        HintText.Text = S.HiddenHint;
        EmptyBtn.Content = S.FolderList;
        FoldBtn.Content = S.FoldAll;
        HideBtn.Content = S.HideList;

        VolBar.Value = st.Volume;
        player.Volume = st.Volume;
        rampTimer.Tick += (_, _) => RampGain();
        player.MediaOpened += (_, _) => OnOpened();
        player.MediaEnded += (_, _) => OnEnded();
        player.MediaFailed += (_, _) => OnFailed();

        SeekBar.AddHandler(PreviewMouseLeftButtonDownEvent, new MouseButtonEventHandler((_, _) => dragging = true), true);
        SeekBar.AddHandler(PreviewMouseLeftButtonUpEvent, new MouseButtonEventHandler((_, _) =>
        {
            if (dragging && current != null) player.Position = TimeSpan.FromSeconds(SeekBar.Value);
            dragging = false;
        }), true);

        ui.Tick += (_, _) => Tick();
        ui.Start();
        scanTimer.Tick += async (_, _) => await RefreshAsync();
        scanTimer.Start();

        UpdateUi();
        Loaded += async (_, _) =>
        {
            await RefreshAsync(first: true);
            // 성능 측정용: 환경변수가 있으면 목록을 연 채로 시작한다
            if (Environment.GetEnvironmentVariable("FOPLE_TEST_OPENLIST") == "1") SetListOpen(true);
        };
    }

    // ───────────────────────── 창 ─────────────────────────

    void TopBar_MouseDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ChangedButton == MouseButton.Left && e.ClickCount == 1)
        {
            try { DragMove(); } catch { }
        }
    }

    void Minimize_Click(object sender, RoutedEventArgs e) => HideToTray();
    void Close_Click(object sender, RoutedEventArgs e) => Close();

    // ───────────────────────── 시스템 트레이 ─────────────────────────

    System.Windows.Forms.NotifyIcon? tray;

    void EnsureTray()
    {
        if (tray != null) return;
        System.Drawing.Icon? icon = null;
        try
        {
            var res = Application.GetResourceStream(new Uri("pack://application:,,,/Assets/fople.ico"));
            if (res != null)
                using (res.Stream)
                    icon = new System.Drawing.Icon(res.Stream, System.Windows.Forms.SystemInformation.SmallIconSize);
        }
        catch { }

        var menu = new System.Windows.Forms.ContextMenuStrip();
        menu.Items.Add(S.TrayOpen, null, (_, _) => RestoreFromTray());
        menu.Items.Add(new System.Windows.Forms.ToolStripSeparator());
        menu.Items.Add(S.TrayPlayPause, null, (_, _) => TogglePlay());
        menu.Items.Add(S.TrayPrev, null, (_, _) => Prev_Click(this, new RoutedEventArgs()));
        menu.Items.Add(S.TrayNext, null, (_, _) => Next_Click(this, new RoutedEventArgs()));
        menu.Items.Add(new System.Windows.Forms.ToolStripSeparator());
        normItem = new System.Windows.Forms.ToolStripMenuItem(S.TrayNormalize) { Checked = st.Normalize, CheckOnClick = true };
        normItem.CheckedChanged += (_, _) => Dispatcher.BeginInvoke(() => SetNormalize(normItem.Checked));
        menu.Items.Add(normItem);
        menu.Items.Add(new System.Windows.Forms.ToolStripSeparator());
        menu.Items.Add(S.TrayExit, null, (_, _) => Close());

        tray = new System.Windows.Forms.NotifyIcon
        {
            Icon = icon ?? System.Drawing.SystemIcons.Application,
            Text = AppInfo.Name,
            ContextMenuStrip = menu
        };
        tray.MouseClick += (_, e) =>
        {
            if (e.Button == System.Windows.Forms.MouseButtons.Left) RestoreFromTray();
        };
        UpdateTrayText();
    }

    /// <summary>창을 숨기고 시계 옆 트레이 아이콘으로 들어간다. 음악은 계속 나온다.</summary>
    void HideToTray()
    {
        EnsureTray();
        tray!.Visible = true;
        Hide();

        // 창이 안 보이는 동안은 폴더 확인을 느리게 하고, 쓰고 남은 메모리를 한 번 정리한다
        scanTimer.Interval = TimeSpan.FromSeconds(30);
        GCSettings.LargeObjectHeapCompactionMode = GCLargeObjectHeapCompactionMode.CompactOnce;
        GC.Collect(GC.MaxGeneration, GCCollectionMode.Forced, blocking: true, compacting: true);

        // 성능 측정용: 관리 메모리와 전체 메모리를 기록한다
        if (Environment.GetEnvironmentVariable("FOPLE_TEST_OPENLIST") == "1")
        {
            try
            {
                var info = GC.GetGCMemoryInfo();
                using var me = System.Diagnostics.Process.GetCurrentProcess();
                File.WriteAllText(Path.Combine(Settings.Dir, "mem.txt"),
                    $"managedLive={GC.GetTotalMemory(false) / 1048576.0:N1}MB committed={info.TotalCommittedBytes / 1048576.0:N1}MB " +
                    $"private={me.PrivateMemorySize64 / 1048576.0:N1}MB ws={me.WorkingSet64 / 1048576.0:N1}MB");
            }
            catch { }
        }
    }

    void RestoreFromTray()
    {
        scanTimer.Interval = TimeSpan.FromSeconds(5);
        Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
        if (tray != null) tray.Visible = false;
    }

    void UpdateTrayText()
    {
        if (tray == null) return;
        var t = current == null ? AppInfo.Name : current.Display;
        tray.Text = t.Length > 60 ? t[..60] : t;   // 트레이 툴팁은 63자까지
    }

    // ───────────────────────── 볼륨 (휠 / 방향키) ─────────────────────────

    void AdjustVolume(double delta)
    {
        VolBar.Value = Math.Clamp(Math.Round((VolBar.Value + delta) * 100) / 100, 0, 1);
        VolToastText.Text = S.Volume((int)Math.Round(VolBar.Value * 100));
        VolToast.BeginAnimation(OpacityProperty, null);   // 진행 중인 사라짐 애니메이션을 끊고 바로 보이게
        VolToast.Opacity = 1;
        VolToast.BeginAnimation(OpacityProperty, new DoubleAnimation
        {
            From = 1,
            To = 0,
            BeginTime = TimeSpan.FromMilliseconds(900),
            Duration = TimeSpan.FromMilliseconds(500)
        });
    }

    /// <summary>창 위에서 휠을 굴리면 볼륨 조절. 곡 목록 위에서는 목록이 스크롤되고, Ctrl+휠은 어디서나 볼륨.</summary>
    void Window_PreviewMouseWheel(object sender, MouseWheelEventArgs e)
    {
        bool ctrl = (Keyboard.Modifiers & ModifierKeys.Control) != 0;
        bool overList = ListLayer.Visibility == Visibility.Visible && ListLayer.IsMouseOver;
        if (overList && !ctrl) return;
        AdjustVolume(e.Delta > 0 ? 0.05 : -0.05);
        e.Handled = true;
    }

    /// <summary>폴더가 전부 접혀 곡 줄이 없을 때, 빈 바탕을 누르면 목록이 숨겨진다.</summary>
    void ListLayer_Click(object sender, MouseButtonEventArgs e)
    {
        if (!AllFolded) return;
        for (var d = e.OriginalSource as DependencyObject; d != null && d != ListLayer; d = ParentOf(d))
            if (d is ListBoxItem or ButtonBase) return;
        SetListOpen(false);
    }

    /// <summary>글자 조각(Run)처럼 화면 요소가 아닌 것도 안전하게 부모를 찾는다.</summary>
    static DependencyObject? ParentOf(DependencyObject d)
    {
        try
        {
            if (d is Visual or System.Windows.Media.Media3D.Visual3D) return VisualTreeHelper.GetParent(d);
            if (d is ContentElement ce) return ContentOperations.GetParent(ce) ?? LogicalTreeHelper.GetParent(d);
            return LogicalTreeHelper.GetParent(d);
        }
        catch { return null; }
    }

    // ───────────────────────── 폴더 스캔 ─────────────────────────

    async Task RefreshAsync(bool first = false, bool force = false)
    {
        if (scanning) return;
        scanning = true;
        try
        {
            var folders = st.Folders.ToList();
            var result = await Task.Run(() => Library.Scan(folders));
            var sig = Library.Signature(result);
            if (!first && !force && sig == lastSig) return;
            lastSig = sig;
            scanned = result;

            // 폴더 트리를 다시 만들고, 새로 생긴 폴더는 상위 폴더의 선택 상태를 따라가게 한다
            if (sel.Rebuild(result, folders)) sel.Save();
            ApplySelection(first);
        }
        finally { scanning = false; }
    }

    /// <summary>켜 둔 폴더의 곡만 골라 목록과 재생 순서에 반영한다.</summary>
    void ApplySelection(bool first)
    {
        var filtered = scanned.Where(t => !sel.Excluded.Contains(t.FolderKey)).ToList();
        if (st.SortByDate)
            filtered.Sort((a, b) => b.Modified.CompareTo(a.Modified));
        foreach (var t in filtered)
        {
            t.Excluded = excludedTracks.Contains(t.FilePath);
            if (tags.TryGetValue(t.FilePath, out var ti) && ti.M == t.Modified.Ticks)
            {
                if (!string.IsNullOrWhiteSpace(ti.T)) t.Title = ti.T;
                t.Artist = ti.A;
            }
        }
        ApplyLibrary(filtered, first);
        StartTagLoad(filtered);
        EnqueueLoud(playable);
    }

    void ApplyLibrary(List<Track> newAll, bool first)
    {
        var newPlayable = newAll.Where(t => !t.Excluded).ToList();
        var map = new Dictionary<string, Track>(StringComparer.OrdinalIgnoreCase);
        foreach (var t in newPlayable) map[t.FilePath] = t;
        var curPath = current?.FilePath;
        var paths = newPlayable.Select(t => t.FilePath).ToList();

        if (first || order.Count == 0)
        {
            all = newAll;
            playable = newPlayable;
            byPath = map;
            Track? start = null;
            if (first && st.LastPath != null && map.TryGetValue(st.LastPath, out var s)) start = s;
            NumberTracks();
            var curKey = start?.FilePath ?? (curPath != null && map.ContainsKey(curPath) ? curPath : null);
            var saved = first ? OrderStore.Load() : null;
            // 저장된 들은 곡 기록은 섞기 상태가 같을 때만 이어 쓴다
            bool useSaved = saved != null && saved.Shuffle == st.Shuffle;
            po.Restore(paths, st.Shuffle, useSaved ? saved!.Played : null, useSaved ? saved!.Order : null, curKey);
            SyncOrder();
            if (first && start != null)
            {
                pendingSeek = st.LastPos;
                PlayTrack(start, false);
            }
        }
        else
        {
            // 순서와 들은 기록은 그대로 두고, 새 곡만 안 들은 곡 사이에 섞어 넣는다
            all = newAll;
            playable = newPlayable;
            byPath = map;
            NumberTracks();
            po.UpdateLibrary(paths);
            SyncOrder();
            SaveOrder();
        }

        if (curPath != null && map.TryGetValue(curPath, out var nc))
        {
            current = nc;
            nc.Playing = true;
        }
        else if (curPath != null)
        {
            player.Stop();
            player.Close();
            current = null;
            isPlaying = false;
            hasCover = false;
            BgImage.Source = null;
            FrontImage.Source = null;
            durationSec = 0;
            SeekBar.Value = 0;
            PosText.Text = "0:00";
            DurText.Text = "0:00";
        }
        pos = po.Pos;

        RebuildRows();
        UpdateUi();
    }

    void NumberTracks()
    {
        for (int i = 0; i < all.Count; i++) all[i].No = i + 1;
    }

    void StartTagLoad(List<Track> list)
    {
        tagCts?.Cancel();
        var cts = tagCts = new CancellationTokenSource();
        var todo = list.Where(t => !tags.TryGetValue(t.FilePath, out var ti) || ti.M != t.Modified.Ticks).ToList();
        if (todo.Count == 0) return;

        Task.Run(() =>
        {
            var batch = new List<(Track, string, string)>();
            int n = 0;
            void Flush()
            {
                if (batch.Count == 0) return;
                var b = batch.ToArray();
                batch.Clear();
                Dispatcher.BeginInvoke(() =>
                {
                    foreach (var (t, title, artist) in b)
                    {
                        if (!string.IsNullOrWhiteSpace(title)) t.Title = title;
                        t.Artist = artist;
                    }
                    UpdateTitleLabel();
                });
            }

            foreach (var t in todo)
            {
                if (cts.IsCancellationRequested) break;
                var (title, artist) = Library.ReadTag(t.FilePath);
                tags[t.FilePath] = new TagInfo { T = title, A = artist, M = t.Modified.Ticks };
                batch.Add((t, title, artist));
                if (batch.Count >= 40) Flush();
                if (++n % 200 == 0) Library.SaveTags(tags);
            }
            Flush();
            Library.SaveTags(tags);
        });
    }

    // ───────────────────────── 폴더 선택 (폴더 창에서 호출) ─────────────────────────

    public void CommitSelection() => ApplySelection(false);

    public void ToggleFolder(string key, bool deferApply = false)
    {
        var (check, affected) = sel.Toggle(key);
        if (check)
        {
            // 새로 켠 폴더는 펼친 채로 목록을 보여준다
            collapsed.ExceptWith(affected);
            listOpen = true;
        }
        if (!deferApply) ApplySelection(false);
    }

    public void ToggleOwn(string key, bool deferApply = false)
    {
        if (sel.ToggleOwn(key) && !deferApply) ApplySelection(false);
    }

    public void SoloFolder(string key, bool deferApply = false)
    {
        var keep = sel.Solo(key);
        collapsed.ExceptWith(keep);
        listOpen = true;
        if (!deferApply) ApplySelection(false);
    }

    public void ApplyPreset(string name, bool deferApply = false)
    {
        sel.ApplyPreset(name);
        if (!deferApply) ApplySelection(false);
    }

    public async Task AddFoldersAsync(IEnumerable<string> paths)
    {
        bool added = false;
        foreach (var raw in paths)
        {
            var p = Library.NormRoot(raw);
            if (st.Folders.Any(x => Same(x, p))) continue;
            st.Folders.Add(p);
            collapsed.RemoveWhere(k => Same(k, p) || k.StartsWith(p.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase));
            added = true;
        }
        if (!added) return;
        st.Save();
        listOpen = true;   // 추가한 폴더가 펼쳐진 채로 나온다
        await ForceRefreshAsync();
    }

    public async Task RemoveFolderAsync(string root)
    {
        st.Folders.RemoveAll(x => Same(x, root));
        sel.ForgetRoot(root);
        collapsed.RemoveWhere(k => Same(k, root) || k.StartsWith(root.TrimEnd('\\') + "\\", StringComparison.OrdinalIgnoreCase));
        st.Save();
        await ForceRefreshAsync();
    }

    async Task ForceRefreshAsync()
    {
        while (scanning) await Task.Delay(50);
        await RefreshAsync(force: true);
    }

    async void Folders_Click(object sender, RoutedEventArgs e)
    {
        var w = new FoldersWindow(this) { Owner = this };
        w.ShowDialog();
        st.Save();
        UpdateListUi();
        if (listOpen) SetListOpen(true);
        await Task.CompletedTask;
    }

    // ───────────────────────── 목록 ─────────────────────────

    bool ShowHeadersNow => st.ShowHeaders && !st.SortByDate;
    bool AllFolded => ShowHeadersNow && all.Count > 0 && all.All(t => collapsed.Contains(t.FolderKey));

    void RebuildRows()
    {
        var sv = FindScroll(RowList);
        double offset = sv?.VerticalOffset ?? 0;
        bool headers = ShowHeadersNow;

        var list = new List<Row>(all.Count + 16);
        int i = 0;
        while (i < all.Count)
        {
            var key = all[i].FolderKey;
            int end = i;
            if (headers)
            {
                while (end < all.Count && all[end].FolderKey == key) end++;
                bool folded = collapsed.Contains(key);
                list.Add(new HeaderRow { Key = key, Name = all[i].Folder, Count = end - i, Folded = folded });
                if (!folded)
                {
                    for (int j = i; j < end; j++) { all[j].ShowFolderSub = false; list.Add(all[j]); }
                }
            }
            else
            {
                all[i].ShowFolderSub = true;
                list.Add(all[i]);
                end = i + 1;
            }
            i = end;
        }
        RowList.ItemsSource = list;

        if (offset > 0)
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () => FindScroll(RowList)?.ScrollToVerticalOffset(offset));
        UpdateListUi();
    }

    static ScrollViewer? FindScroll(DependencyObject d)
    {
        if (d is ScrollViewer s) return s;
        for (int i = 0; i < VisualTreeHelper.GetChildrenCount(d); i++)
        {
            var r = FindScroll(VisualTreeHelper.GetChild(d, i));
            if (r != null) return r;
        }
        return null;
    }

    void SetListOpen(bool open)
    {
        listOpen = open;
        UpdateListUi();
        if (open && current != null && RowList.Items.Contains(current))
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () => RowList.ScrollIntoView(current));
    }

    /// <summary>목록 표시 상태에 따라 화면과 커버 진하기를 맞춘다.</summary>
    void UpdateListUi()
    {
        bool empty = all.Count == 0;
        ListLayer.Visibility = listOpen && !empty ? Visibility.Visible : Visibility.Collapsed;
        HiddenLayer.Visibility = listOpen && !empty ? Visibility.Collapsed : Visibility.Visible;
        HintText.Visibility = empty ? Visibility.Collapsed : Visibility.Visible;
        EmptyPanel.Visibility = empty ? Visibility.Visible : Visibility.Collapsed;
        EmptyText.Text = st.Folders.Count == 0 ? S.AddFolderPrompt : S.NoMusic;
        bool headers = ShowHeadersNow;
        FoldCol.Width = headers ? new GridLength(1, GridUnitType.Star) : new GridLength(0);
        FoldBtn.Visibility = headers ? Visibility.Visible : Visibility.Collapsed;
        FoldBtn.Content = AllFolded ? S.UnfoldAll : S.FoldAll;
        ApplyCoverOpacity();
        var (selF, totF) = sel.FolderCounts();
        StatusText.Text = st.Folders.Count == 0 ? S.StatusNoFolder
            : S.Status(selF, totF, playable.Count, Math.Max(scanned.Count, all.Count));
    }

    /// <summary>곡 줄이 안 보일 때(목록 숨김 / 폴더 전부 접힘)는 커버를 또렷하게.</summary>
    void ApplyCoverOpacity()
    {
        bool empty = all.Count == 0;
        bool clear = !empty && (!listOpen || AllFolded);
        Animate(BgImage, hasCover ? BgAlpha : 0);
        Animate(FrontImage, hasCover ? (clear ? ClearFrontAlpha : FrontAlpha) : 0);
        Animate(Scrim, hasCover ? (clear ? ClearScrimAlpha : ScrimAlpha) : 0);
    }

    readonly Dictionary<UIElement, double> animTargets = new();

    /// <summary>목표 값이 바뀔 때만 애니메이션을 새로 시작한다 (같은 값으로 계속 다시 시작하지 않게).</summary>
    void Animate(UIElement e, double to)
    {
        if (animTargets.TryGetValue(e, out var cur) && cur == to) return;
        animTargets[e] = to;
        e.BeginAnimation(OpacityProperty, new DoubleAnimation(to, TimeSpan.FromMilliseconds(450)));
    }

    DispatcherTimer? rowHoldTimer;
    bool rowHeld;

    void Row_Down(object sender, MouseButtonEventArgs e)
    {
        rowHeld = false;
        rowHoldTimer?.Stop();
        if (sender is ListBoxItem { DataContext: Track t })
        {
            var tm = rowHoldTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
            tm.Tick += (_, _) =>
            {
                tm.Stop();
                rowHeld = true;
                ShowTrackMenu(t);
            };
            tm.Start();
        }
    }

    void Row_Leave(object sender, MouseEventArgs e) => rowHoldTimer?.Stop();

    void Row_RightClick(object sender, MouseButtonEventArgs e)
    {
        rowHoldTimer?.Stop();
        if (sender is ListBoxItem { DataContext: Track t })
        {
            ShowTrackMenu(t);
            e.Handled = true;
        }
    }

    void Row_Click(object sender, MouseButtonEventArgs e)
    {
        rowHoldTimer?.Stop();
        if (rowHeld) { rowHeld = false; e.Handled = true; return; }
        if (sender is not ListBoxItem item) return;
        if (item.DataContext is HeaderRow h)
        {
            if (!collapsed.Remove(h.Key)) collapsed.Add(h.Key);
            st.Collapsed = collapsed.ToList();
            st.Save();
            RebuildRows();
        }
        else if (item.DataContext is Track t)
        {
            if (t.Excluded)
            {
                ShowTrackMenu(t);
            }
            else
            {
                // 순서와 들은 기록은 그대로 두고 이 곡만 지금 곡으로 삼는다
                po.Select(t.FilePath);
                SyncOrder();
                PlayTrack(t, true);
                SaveOrder();
                SetListOpen(false);
            }
        }
        // 줄을 눌렀을 때의 처리는 여기서 끝낸다. 아래쪽 "빈 바탕 클릭" 처리로 넘어가지 않게 한다
        // (줄을 다시 만든 직후라 클릭한 요소가 이미 사라져 있다).
        e.Handled = true;
    }

    void ShowTrackMenu(Track t)
    {
        var toggle = TrackMenuWindow.Show(this, t.Display, t.Excluded ? S.IncludeTrack : S.ExcludeTrack);
        if (toggle) SetTrackExcluded(t.FilePath, !t.Excluded);
    }

    public void SetTrackExcluded(string path, bool exclude)
    {
        bool wasPlayingCurrent = exclude && current != null && Same(current.FilePath, path);
        bool resumePlay = wasPlayingCurrent && isPlaying;
        int prevPos = pos;

        if (exclude) excludedTracks.Add(path); else excludedTracks.Remove(path);
        st.ExcludedTracks = excludedTracks.ToList();
        st.Save();
        ApplySelection(false);

        if (wasPlayingCurrent && order.Count > 0 && resumePlay)
        {
            int nextIdx = prevPos < order.Count ? prevPos : (st.Repeat == 1 ? 0 : -1);
            if (nextIdx >= 0) PlayAt(nextIdx, true);
        }
    }

    public void RestoreAllExcludedTracks()
    {
        if (excludedTracks.Count == 0) return;
        excludedTracks.Clear();
        st.ExcludedTracks.Clear();
        st.Save();
        ApplySelection(false);
    }

    public List<(string path, string display)> GetExcludedTracks()
    {
        var byFile = scanned.ToDictionary(t => t.FilePath, t => t, StringComparer.OrdinalIgnoreCase);
        return excludedTracks
            .OrderBy(p => p, StringComparer.OrdinalIgnoreCase)
            .Select(p => (p, byFile.TryGetValue(p, out var t) ? t.Display : Path.GetFileNameWithoutExtension(p)))
            .ToList();
    }

    void Hidden_Click(object sender, MouseButtonEventArgs e)
    {
        if (all.Count > 0) SetListOpen(true);
    }

    void HideList_Click(object sender, RoutedEventArgs e) => SetListOpen(false);

    void FoldAll_Click(object sender, RoutedEventArgs e)
    {
        if (AllFolded) collapsed.Clear();
        else foreach (var t in all) collapsed.Add(t.FolderKey);
        st.Collapsed = collapsed.ToList();
        st.Save();
        RebuildRows();
    }

    // ───────────────────────── 재생 ─────────────────────────

    static Uri ToUri(string p)
    {
        if (p.StartsWith(@"\\"))
        {
            var parts = p[2..].Split('\\', 2);
            return new UriBuilder { Scheme = "file", Host = parts[0], Path = parts.Length > 1 ? parts[1].Replace('\\', '/') : "" }.Uri;
        }
        return new UriBuilder { Scheme = "file", Host = "", Path = p.Replace('\\', '/') }.Uri;
    }

    void PlayTrack(Track t, bool play)
    {
        if (current != null) current.Playing = false;
        current = t;
        t.Playing = true;
        durationSec = 0;
        try
        {
            SetGainFor(t);
            player.Open(ToUri(t.FilePath));
            if (play) player.Play(); else player.Pause();
        }
        catch { OnFailed(); return; }
        isPlaying = play;
        UpdateUi();
        LoadCover(t);
        EnqueueLookahead();
        // 목록이 펼쳐져 있고 곡이 목록에 보이는 상태(접힌 폴더가 아님)면 그 곡으로 따라간다
        if (listOpen && RowList.Items.Contains(t))
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () => RowList.ScrollIntoView(t));
    }

    void PlayAt(int i, bool play)
    {
        if (i < 0 || i >= order.Count) return;
        po.Navigate(i);
        SyncOrder();
        PlayTrack(order[pos], play);
        SaveOrder();
    }

    async void LoadCover(Track t)
    {
        var img = await Task.Run(() => Library.LoadCover(t.FilePath));
        if (current == null || !Same(current.FilePath, t.FilePath)) return;
        hasCover = img != null;
        BgImage.Source = img == null ? null : MakeBlurred(img);
        FrontImage.Source = img;
        ApplyCoverOpacity();
    }

    /// <summary>
    /// 흐린 바탕용 그림을 160px 크기로 한 번만 만들어 둔다. 창 전체에 실시간 흐림 효과를 거는 것보다
    /// 메모리와 그래픽 부담이 훨씬 작다.
    /// </summary>
    static ImageSource MakeBlurred(BitmapSource src)
    {
        const int S = 160, Pad = 40;   // Pad: 가장자리가 투명하게 번지지 않도록 바깥까지 그린 뒤 잘라낸다
        var img = new Image
        {
            Source = src,
            Stretch = Stretch.UniformToFill,
            Width = S + 2 * Pad,
            Height = S + 2 * Pad,
            Effect = new BlurEffect { Radius = 16, KernelType = KernelType.Gaussian }
        };
        var host = new Canvas { Width = S, Height = S, ClipToBounds = true };
        Canvas.SetLeft(img, -Pad);
        Canvas.SetTop(img, -Pad);
        host.Children.Add(img);
        host.Measure(new Size(S, S));
        host.Arrange(new Rect(0, 0, S, S));
        var rtb = new RenderTargetBitmap(S, S, 96, 96, PixelFormats.Pbgra32);
        rtb.Render(host);
        rtb.Freeze();
        return rtb;
    }

    void OnOpened()
    {
        failCount = 0;
        if (player.NaturalDuration.HasTimeSpan)
        {
            durationSec = player.NaturalDuration.TimeSpan.TotalSeconds;
            SeekBar.Maximum = Math.Max(1, durationSec);
            DurText.Text = Fmt(durationSec);
        }
        if (pendingSeek > 0)
        {
            player.Position = TimeSpan.FromSeconds(Math.Min(pendingSeek, Math.Max(0, durationSec - 1)));
            pendingSeek = 0;
        }
    }

    void OnEnded()
    {
        if (st.Repeat == 2)
        {
            player.Position = TimeSpan.Zero;
            player.Play();
            return;
        }
        GoNext();
    }

    void OnFailed()
    {
        // 못 읽는 파일은 건너뛰되, 연달아 실패하면 멈춘다
        if (++failCount > 5) { isPlaying = false; UpdateUi(); return; }
        GoNext();
    }

    /// <summary>다음 곡으로. 끝에 닿으면 전체 반복일 때만 처음부터(섞기면 새로 섞어서).</summary>
    void GoNext()
    {
        if (order.Count == 0) return;
        if (pos + 1 < order.Count) { PlayAt(pos + 1, true); return; }
        if (st.Repeat == 1)
        {
            // 한 바퀴가 끝났다: 들은 기록을 지우고 새 바퀴를 시작한다(섞기면 새로 섞는다)
            po.NewRound(playable.Select(t => t.FilePath).ToList());
            SyncOrder();
            PlayAt(0, true);
            return;
        }
        isPlaying = false;
        player.Pause();
        player.Position = TimeSpan.Zero;
        UpdateUi();
    }

    void Play_Click(object sender, RoutedEventArgs e) => TogglePlay();

    void TogglePlay()
    {
        if (current == null)
        {
            if (playable.Count == 0) return;
            PlayAt(0, true);
            return;
        }
        if (isPlaying) player.Pause();
        else
        {
            if (sleepEndUtc == null && sleepFade < 1) { sleepFade = 1; ApplyVolume(); }
            player.Play();
        }
        isPlaying = !isPlaying;
        UpdateUi();
    }

    void Next_Click(object sender, RoutedEventArgs e)
    {
        if (current == null) { TogglePlay(); return; }
        GoNext();
    }

    void Prev_Click(object sender, RoutedEventArgs e)
    {
        if (current == null) return;
        if (player.Position.TotalSeconds > 3 || pos <= 0)
        {
            if (pos <= 0 && st.Repeat == 1 && player.Position.TotalSeconds <= 3 && order.Count > 1)
                PlayAt(order.Count - 1, true);
            else
                player.Position = TimeSpan.Zero;
            return;
        }
        PlayAt(pos - 1, true);
    }

    void Shuffle_Click(object sender, RoutedEventArgs e)
    {
        st.Shuffle = !st.Shuffle;
        // 들은 곡 기록은 그대로 두고, 안 들은 곡만 새로 섞는다(끄면 목록 순서)
        po.SetShuffle(playable.Select(t => t.FilePath).ToList(), st.Shuffle);
        SyncOrder();
        SaveOrder();
        st.Save();
        UpdateUi();
    }

    void Repeat_Click(object sender, RoutedEventArgs e)
    {
        st.Repeat = (st.Repeat + 1) % 3;
        st.Save();
        UpdateUi();
    }

    void Vol_Changed(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (!IsLoaded) return;
        st.Volume = VolBar.Value;
        ApplyVolume();
    }

    // ───────────────────────── 화면 갱신 ─────────────────────────

    static string Fmt(double sec)
    {
        int s = (int)Math.Max(0, sec);
        return $"{s / 60}:{s % 60:00}";
    }

    void UpdateTitleLabel()
    {
        NowTitle.Text = current == null ? "- - -" : current.Display;
        UpdateTrayText();
    }

    void UpdateUi()
    {
        UpdateTitleLabel();
        PlayGlyph.Text = isPlaying ? "" : "";
        ShuffleGlyph.Foreground = st.Shuffle ? Green : Dim;
        RepeatGlyph.Text = st.Repeat == 2 ? "" : "";
        RepeatGlyph.Foreground = st.Repeat != 0 ? Green : Dim;
        if (RowList != null) UpdateListUi();
    }

    void Tick()
    {
        if (sleepEndUtc.HasValue)
        {
            double rem = (sleepEndUtc.Value - DateTime.UtcNow).TotalSeconds;
            if (rem <= 0)
            {
                sleepEndUtc = null;
                sleepFade = 1;
                if (isPlaying) { player.Pause(); isPlaying = false; }
                ApplyVolume();
                UpdateUi();
                UpdateSleepUi();
            }
            else if (rem <= 8.0)
            {
                sleepFade = Math.Clamp(rem / 8.0, 0, 1);
                ApplyVolume();
                UpdateSleepUi();
            }
            else
            {
                if (sleepFade < 1) { sleepFade = 1; ApplyVolume(); }
                UpdateSleepUi();
            }
        }
        if (current == null) return;
        if (!IsVisible)
        {
            // 트레이에 숨어 있을 때는 화면을 갱신하지 않고 위치 저장만 한다
            if (isPlaying && (DateTime.UtcNow - lastSave).TotalSeconds >= 5) SaveState();
            return;
        }
        double p = player.Position.TotalSeconds;
        if (!dragging)
        {
            SeekBar.Value = Math.Min(p, SeekBar.Maximum);
            PosText.Text = Fmt(p);
        }
        else PosText.Text = Fmt(SeekBar.Value);

        if (isPlaying && (DateTime.UtcNow - lastSave).TotalSeconds >= 5) SaveState();
    }

    void SaveState()
    {
        lastSave = DateTime.UtcNow;
        st.LastPath = current?.FilePath;
        st.LastPos = player.Position.TotalSeconds;
        st.Collapsed = collapsed.ToList();
        st.Save();
    }

    void Window_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Space) { TogglePlay(); e.Handled = true; }
        else if (e.Key == Key.Escape && listOpen) { SetListOpen(false); e.Handled = true; }
        else if (e.Key == Key.Up && !listOpen) { AdjustVolume(0.05); e.Handled = true; }
        else if (e.Key == Key.Down && !listOpen) { AdjustVolume(-0.05); e.Handled = true; }
    }

    void Window_Closing(object? sender, System.ComponentModel.CancelEventArgs e)
    {
        if (tray != null) { tray.Visible = false; tray.Dispose(); tray = null; }
        SaveState();
        player.Close();
        tagCts?.Cancel();
        Library.SaveTags(tags);
        Loudness.Save();
    }
}
