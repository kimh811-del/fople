using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Microsoft.Win32;

namespace Fople;

/// <summary>폴더 목록: 폴더 트리(체크), 저장한 조합, 폴더 추가/제거.</summary>
public partial class FoldersWindow : Window
{
    readonly MainWindow main;
    bool dirty;

    public FoldersWindow(MainWindow main)
    {
        InitializeComponent();
        this.main = main;
        Title = S.FolderList;
        TitleText.Text = S.FolderList;
        HintText.Text = S.TreeHint;
        AddBtn.Content = S.Add;
        SaveBtn.Content = S.SaveCombo;
        CloseBtn.Content = S.Close;
        Closed += (_, _) => { if (dirty) main.CommitSelection(); };
        Refresh(rebuildTree: true);
    }

    void Refresh(bool rebuildTree = false)
    {
        if (rebuildTree)
        {
            double offset = TreeScroll.VerticalOffset;
            Tree.ItemsSource = null;
            Tree.ItemsSource = main.Sel.Tree.ToList();
            Tree.UpdateLayout();
            TreeScroll.ScrollToVerticalOffset(offset);
        }

        SaveBtn.Visibility = main.Sel.Tree.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        HintText.Visibility = main.Sel.Tree.Count > 0 ? Visibility.Visible : Visibility.Collapsed;

        PresetPanel.Children.Clear();
        foreach (var p in main.Sel.Presets.ToList())
        {
            bool active = p.Name == main.Sel.Active;
            var chip = new Border
            {
                CornerRadius = new CornerRadius(16),
                BorderThickness = new Thickness(1),
                BorderBrush = active ? (Brush)FindResource("LcdGreen") : new SolidColorBrush(Color.FromArgb(0x59, 0xE8, 0xF0, 0xE8)),
                Background = active ? new SolidColorBrush(Color.FromArgb(0x33, 0x7C, 0xF2, 0x9A)) : Brushes.Transparent,
                Margin = new Thickness(0, 0, 8, 6),
                Cursor = Cursors.Hand
            };
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            var name = p.Name;
            var label = new TextBlock
            {
                Text = name,
                Margin = new Thickness(14, 5, 6, 5),
                Foreground = active ? (Brush)FindResource("LcdGreen") : (Brush)FindResource("TextMain")
            };
            var del = new TextBlock
            {
                Text = "×",
                FontSize = 16,
                Margin = new Thickness(2, 2, 12, 2),
                VerticalAlignment = VerticalAlignment.Center,
                Opacity = 0.6,
                Cursor = Cursors.Hand
            };
            del.MouseLeftButtonUp += (_, e) =>
            {
                e.Handled = true;
                if (MessageBox.Show(this, S.DeletePresetMsg(name), S.PresetNameTitle,
                        MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes)
                {
                    main.Sel.DeletePreset(name);
                    Refresh();
                }
            };
            chip.MouseLeftButtonUp += (_, _) =>
            {
                main.ApplyPreset(name, deferApply: true);
                dirty = true;
                Refresh();
            };
            row.Children.Add(label);
            row.Children.Add(del);
            chip.Child = row;
            PresetPanel.Children.Add(chip);
        }
    }

    // 길게 누르기: 하위 폴더가 있는 폴더에서 이 폴더의 곡만 켜고 끈다
    System.Windows.Threading.DispatcherTimer? holdTimer;
    bool held;

    void Row_Down(object sender, MouseButtonEventArgs e)
    {
        held = false;
        holdTimer?.Stop();
        if (((FrameworkElement)sender).DataContext is FolderNode { CanToggleOwn: true } n)
        {
            var t = holdTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
            t.Tick += (_, _) =>
            {
                t.Stop();
                held = true;
                main.ToggleOwn(n.Key, deferApply: true);
                dirty = true;
                Refresh();
            };
            t.Start();
        }
    }

    void Row_Leave(object sender, MouseEventArgs e) => holdTimer?.Stop();

    void Row_Click(object sender, MouseButtonEventArgs e)
    {
        holdTimer?.Stop();
        if (held) { held = false; return; }   // 길게 눌러서 이미 처리했다
        if (((FrameworkElement)sender).DataContext is FolderNode n)
        {
            main.ToggleFolder(n.Key, deferApply: true);
            dirty = true;
            Refresh();
        }
    }

    void Row_RightClick(object sender, MouseButtonEventArgs e)
    {
        if (((FrameworkElement)sender).DataContext is FolderNode n)
        {
            main.SoloFolder(n.Key, deferApply: true);
            dirty = true;
            Refresh();
        }
    }

    async void Remove_Click(object sender, RoutedEventArgs e)
    {
        if (((FrameworkElement)sender).Tag is FolderNode { RootPath: { } root })
        {
            await main.RemoveFolderAsync(root);
            dirty = false;
            Refresh(rebuildTree: true);
        }
    }

    async void Add_Click(object sender, RoutedEventArgs e)
    {
        var dlg = new OpenFolderDialog { Multiselect = true };
        if (dlg.ShowDialog(this) != true) return;
        await main.AddFoldersAsync(dlg.FolderNames);
        dirty = false;
        Refresh(rebuildTree: true);
    }

    void SavePreset_Click(object sender, RoutedEventArgs e)
    {
        var name = PromptWindow.Ask(this, S.PresetNameTitle, S.PresetNameHint, main.Sel.Active ?? "");
        if (string.IsNullOrWhiteSpace(name)) return;
        main.Sel.SavePreset(name);
        Refresh();
    }

    void Close_Click(object sender, RoutedEventArgs e) => Close();

    void Title_MouseDown(object sender, MouseButtonEventArgs e)
    {
        if (e.ChangedButton == MouseButton.Left && e.ClickCount == 1)
        {
            try { DragMove(); } catch { }
        }
    }

    protected override void OnKeyDown(KeyEventArgs e)
    {
        if (e.Key == Key.Escape) { Close(); e.Handled = true; }
        base.OnKeyDown(e);
    }
}

/// <summary>이름을 한 줄 입력받는 작은 창.</summary>
public sealed class PromptWindow : Window
{
    readonly TextBox box = new() { Margin = new Thickness(0, 10, 0, 0), Padding = new Thickness(6) };
    public string? Result { get; private set; }

    PromptWindow(string title, string hint, string initial)
    {
        Title = title;
        Width = 360;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = new SolidColorBrush(Color.FromRgb(0x14, 0x19, 0x14));
        Foreground = new SolidColorBrush(Color.FromRgb(0xE8, 0xF0, 0xE8));

        var panel = new StackPanel { Margin = new Thickness(16) };
        panel.Children.Add(new TextBlock { Text = hint, Opacity = 0.6, FontSize = 12 });
        box.Text = initial;
        box.SelectAll();
        panel.Children.Add(box);

        var buttons = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 14, 0, 0) };
        var ok = new Button { Content = S.Save, Margin = new Thickness(0, 0, 8, 0), IsDefault = true };
        ok.Click += (_, _) => { Result = box.Text.Trim(); DialogResult = true; };
        var cancel = new Button { Content = S.Cancel, IsCancel = true };
        buttons.Children.Add(ok);
        buttons.Children.Add(cancel);
        panel.Children.Add(buttons);
        Content = panel;
        Loaded += (_, _) => box.Focus();
    }

    public static string? Ask(Window owner, string title, string hint, string initial)
    {
        var w = new PromptWindow(title, hint, initial) { Owner = owner };
        return w.ShowDialog() == true ? w.Result : null;
    }
}

/// <summary>플레이리스트에서 곡을 우클릭/길게 눌렀을 때 뜨는 설정 창.</summary>
public sealed class TrackMenuWindow : Window
{
    bool chosen;

    TrackMenuWindow(string trackDisplay, string actionText)
    {
        Title = S.TrackMenuTitle;
        Width = 360;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = new SolidColorBrush(Color.FromRgb(0x14, 0x19, 0x14));
        Foreground = new SolidColorBrush(Color.FromRgb(0xE8, 0xF0, 0xE8));

        var panel = new StackPanel { Margin = new Thickness(16) };
        panel.Children.Add(new TextBlock
        {
            Text = trackDisplay,
            FontWeight = FontWeights.Bold,
            FontSize = 14,
            Foreground = (Brush)Application.Current.FindResource("LcdGreen"),
            TextTrimming = TextTrimming.CharacterEllipsis
        });

        var actionBtn = new Button { Content = actionText, Margin = new Thickness(0, 14, 0, 8), HorizontalContentAlignment = HorizontalAlignment.Center };
        actionBtn.Click += (_, _) => { chosen = true; Close(); };
        var closeBtn = new Button { Content = S.Close, IsCancel = true, HorizontalContentAlignment = HorizontalAlignment.Center };
        panel.Children.Add(actionBtn);
        panel.Children.Add(closeBtn);
        Content = panel;
    }

    public static bool Show(Window owner, string trackDisplay, string actionText)
    {
        var w = new TrackMenuWindow(trackDisplay, actionText) { Owner = owner };
        w.ShowDialog();
        return w.chosen;
    }
}

/// <summary>제외된 곡 목록을 보고 다시 복원하는 창.</summary>
public sealed class ExcludedTracksWindow : Window
{
    readonly MainWindow main;
    readonly StackPanel listPanel = new();

    ExcludedTracksWindow(MainWindow main)
    {
        this.main = main;
        Title = S.ExcludedTracksTitle;
        Width = 420;
        Height = 460;
        ResizeMode = ResizeMode.CanResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = new SolidColorBrush(Color.FromRgb(0x14, 0x19, 0x14));
        Foreground = new SolidColorBrush(Color.FromRgb(0xE8, 0xF0, 0xE8));

        var root = new Grid { Margin = new Thickness(16) };
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        root.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        root.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

        root.Children.Add(new TextBlock
        {
            Text = S.ExcludedTracksTitle,
            FontSize = 16,
            FontWeight = FontWeights.Bold,
            Foreground = (Brush)Application.Current.FindResource("LcdGreen"),
            Margin = new Thickness(0, 0, 0, 10)
        });

        var scroll = new ScrollViewer { Content = listPanel, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        Grid.SetRow(scroll, 1);
        root.Children.Add(scroll);

        var footer = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 12, 0, 0) };
        var restoreAll = new Button { Content = S.RestoreAll, Margin = new Thickness(0, 0, 8, 0) };
        restoreAll.Click += (_, _) => { main.RestoreAllExcludedTracks(); RefreshList(); };
        var closeBtn = new Button { Content = S.Close, IsCancel = true };
        footer.Children.Add(restoreAll);
        footer.Children.Add(closeBtn);
        Grid.SetRow(footer, 2);
        root.Children.Add(footer);

        Content = root;
        RefreshList();
    }

    void RefreshList()
    {
        listPanel.Children.Clear();
        var items = main.GetExcludedTracks();
        if (items.Count == 0)
        {
            listPanel.Children.Add(new TextBlock { Text = S.NoExcludedTracks, Opacity = 0.6, Margin = new Thickness(0, 12, 0, 0) });
            return;
        }
        foreach (var (path, display) in items)
        {
            var row = new Grid { Margin = new Thickness(0, 4, 0, 4) };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            row.Children.Add(new TextBlock
            {
                Text = display,
                VerticalAlignment = VerticalAlignment.Center,
                TextTrimming = TextTrimming.CharacterEllipsis,
                Margin = new Thickness(0, 0, 8, 0)
            });
            var btn = new Button { Content = S.Restore, Padding = new Thickness(10, 4, 10, 4) };
            var p = path;
            btn.Click += (_, _) => { main.SetTrackExcluded(p, false); RefreshList(); };
            Grid.SetColumn(btn, 1);
            row.Children.Add(btn);
            listPanel.Children.Add(row);
        }
    }

    public static void Show(Window owner, MainWindow main)
    {
        new ExcludedTracksWindow(main) { Owner = owner }.ShowDialog();
    }
}

/// <summary>취침 타이머 설정 창. 마지막 설정 시간은 유지되고, 켜기를 누를 때 1회성으로 동작한다.</summary>
public sealed class SleepTimerWindow : Window
{
    readonly MainWindow main;
    readonly TextBox hoursBox = new() { Width = 52, Padding = new Thickness(6, 4, 6, 4), TextAlignment = TextAlignment.Center };
    readonly TextBox minsBox = new() { Width = 52, Padding = new Thickness(6, 4, 6, 4), TextAlignment = TextAlignment.Center };

    SleepTimerWindow(MainWindow main)
    {
        this.main = main;
        Title = S.SleepTimer;
        Width = 360;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = new SolidColorBrush(Color.FromRgb(0x14, 0x19, 0x14));
        Foreground = new SolidColorBrush(Color.FromRgb(0xE8, 0xF0, 0xE8));

        var panel = new StackPanel { Margin = new Thickness(16) };
        panel.Children.Add(new TextBlock
        {
            Text = S.SleepTimer,
            FontSize = 16,
            FontWeight = FontWeights.Bold,
            Foreground = (Brush)Application.Current.FindResource("LcdGreen")
        });
        panel.Children.Add(new TextBlock
        {
            Text = S.SleepHint,
            FontSize = 11,
            Opacity = 0.6,
            Margin = new Thickness(0, 4, 0, 12),
            TextWrapping = TextWrapping.Wrap
        });

        // 빠른 프리셋 버튼
        var presets = new WrapPanel { Margin = new Thickness(0, 0, 0, 12) };
        foreach (var (label, totalMin) in new[] { (S.SleepPresetMin(15), 15), (S.SleepPresetMin(30), 30), (S.SleepPresetHr(1), 60), (S.SleepPresetHr(2), 120) })
        {
            var m = totalMin;
            var b = new Button { Content = label, Margin = new Thickness(0, 0, 6, 6), Padding = new Thickness(10, 4, 10, 4) };
            b.Click += (_, _) => { SetInputs(m); };
            presets.Children.Add(b);
        }
        panel.Children.Add(presets);

        // 직접 입력 (시간 / 분) — 마지막 저장값으로 초기화
        SetInputs(main.SavedSleepMinutes);
        var inputRow = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 0, 14) };
        inputRow.Children.Add(hoursBox);
        inputRow.Children.Add(new TextBlock { Text = S.SleepHours, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(6, 0, 14, 0) });
        inputRow.Children.Add(minsBox);
        inputRow.Children.Add(new TextBlock { Text = S.SleepMinutes, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(6, 0, 0, 0) });
        panel.Children.Add(inputRow);

        // 동작 버튼
        var btns = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
        if (main.IsSleepTimerActive)
        {
            var extBtn = new Button { Content = S.SleepExtend, Margin = new Thickness(0, 0, 8, 0) };
            extBtn.Click += (_, _) => { main.ExtendSleepTimer(10); Close(); };
            var cancelBtn = new Button { Content = S.SleepCancel, Margin = new Thickness(0, 0, 8, 0) };
            cancelBtn.Click += (_, _) => { main.CancelSleepTimer(); Close(); };
            btns.Children.Add(extBtn);
            btns.Children.Add(cancelBtn);
        }
        var startBtn = new Button { Content = S.SleepStart, Margin = new Thickness(0, 0, 8, 0), IsDefault = true };
        startBtn.Click += (_, _) =>
        {
            int h = int.TryParse(hoursBox.Text.Trim(), out var hv) ? Math.Clamp(hv, 0, 23) : 0;
            int m = int.TryParse(minsBox.Text.Trim(), out var mv) ? Math.Clamp(mv, 0, 59) : 0;
            int total = h * 60 + m;
            if (total <= 0) total = 1;
            main.StartSleepTimer(total);
            Close();
        };
        var closeBtn = new Button { Content = S.Close, IsCancel = true };
        btns.Children.Add(startBtn);
        btns.Children.Add(closeBtn);
        panel.Children.Add(btns);

        Content = panel;
    }

    void SetInputs(int totalMinutes)
    {
        totalMinutes = Math.Clamp(totalMinutes, 1, 23 * 60 + 59);
        hoursBox.Text = (totalMinutes / 60).ToString();
        minsBox.Text = (totalMinutes % 60).ToString();
    }

    public static void Show(Window owner, MainWindow main)
    {
        new SleepTimerWindow(main) { Owner = owner }.ShowDialog();
    }
}

/// <summary>앱 설정 창: 정렬, 폴더별 구분 표시, 음량맞춤, 제외된 곡 관리, 버전 표시.</summary>
public sealed class SettingsWindow : Window
{
    readonly MainWindow main;
    readonly CheckBox groupBox;
    readonly Button excludedBtn;

    SettingsWindow(MainWindow main)
    {
        this.main = main;
        Title = S.Settings;
        Width = 380;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Background = new SolidColorBrush(Color.FromRgb(0x14, 0x19, 0x14));
        Foreground = new SolidColorBrush(Color.FromRgb(0xE8, 0xF0, 0xE8));

        var panel = new StackPanel { Margin = new Thickness(18) };
        panel.Children.Add(new TextBlock
        {
            Text = S.Settings,
            FontSize = 16,
            FontWeight = FontWeights.Bold,
            Foreground = (Brush)Application.Current.FindResource("LcdGreen"),
            Margin = new Thickness(0, 0, 0, 14)
        });

        // 정렬
        panel.Children.Add(new TextBlock { Text = S.Sort, FontSize = 12, Opacity = 0.7, Margin = new Thickness(0, 0, 0, 6) });
        var sortRow = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 14) };
        var byName = new RadioButton
        {
            Content = S.SortName,
            Foreground = (Brush)Application.Current.FindResource("TextMain"),
            IsChecked = !main.SortByDateOn,
            Margin = new Thickness(0, 0, 16, 0),
            VerticalContentAlignment = VerticalAlignment.Center
        };
        var byDate = new RadioButton
        {
            Content = S.SortNewest,
            Foreground = (Brush)Application.Current.FindResource("TextMain"),
            IsChecked = main.SortByDateOn,
            VerticalContentAlignment = VerticalAlignment.Center
        };
        sortRow.Children.Add(byName);
        sortRow.Children.Add(byDate);
        panel.Children.Add(sortRow);

        // 폴더별로 구분 표시
        groupBox = new CheckBox
        {
            Content = S.GroupByFolder,
            Foreground = (Brush)Application.Current.FindResource("TextMain"),
            FontSize = 13,
            IsChecked = main.ShowHeadersOn,
            IsEnabled = !main.SortByDateOn,
            Margin = new Thickness(0, 0, 0, 10),
            VerticalContentAlignment = VerticalAlignment.Center
        };
        groupBox.Checked += (_, _) => main.SetShowHeaders(true);
        groupBox.Unchecked += (_, _) => main.SetShowHeaders(false);
        panel.Children.Add(groupBox);

        byName.Checked += (_, _) => { main.SetSortByDate(false); groupBox.IsEnabled = true; };
        byDate.Checked += (_, _) => { main.SetSortByDate(true); groupBox.IsEnabled = false; };

        // 음량맞춤
        var normBox = new CheckBox
        {
            Content = S.TrayNormalize,
            Foreground = (Brush)Application.Current.FindResource("TextMain"),
            FontSize = 13,
            IsChecked = main.NormalizeOn,
            Margin = new Thickness(0, 0, 0, 14),
            VerticalContentAlignment = VerticalAlignment.Center
        };
        normBox.Checked += (_, _) => main.SetNormalize(true);
        normBox.Unchecked += (_, _) => main.SetNormalize(false);
        panel.Children.Add(normBox);

        // 제외된 곡 관리
        excludedBtn = new Button { HorizontalAlignment = HorizontalAlignment.Left, Margin = new Thickness(0, 0, 0, 16) };
        excludedBtn.Click += (_, _) => { ExcludedTracksWindow.Show(this, main); RefreshExcludedCount(); };
        RefreshExcludedCount();
        panel.Children.Add(excludedBtn);

        // 하단: 버전 표시 + 닫기
        var footer = new Grid();
        footer.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        footer.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        footer.Children.Add(new TextBlock
        {
            Text = $"{AppInfo.Name} v{MainWindow.AppVersion}",
            FontFamily = new FontFamily("Consolas"),
            FontSize = 11,
            Opacity = 0.5,
            VerticalAlignment = VerticalAlignment.Center
        });
        var closeBtn = new Button { Content = S.Close, IsCancel = true };
        Grid.SetColumn(closeBtn, 1);
        footer.Children.Add(closeBtn);
        panel.Children.Add(footer);

        Content = panel;
    }

    void RefreshExcludedCount()
    {
        int n = main.GetExcludedTracks().Count;
        excludedBtn.Content = S.ExcludedTracksBtn(n);
        excludedBtn.IsEnabled = n > 0;
    }

    public static void Show(Window owner, MainWindow main)
    {
        new SettingsWindow(main) { Owner = owner }.ShowDialog();
    }
}
