using System.ComponentModel;
using System.IO;
using System.Windows;

namespace Fople;

/// <summary>폴더 선택 창에 보이는 한 줄.</summary>
public sealed class FolderNode : INotifyPropertyChanged
{
    public string Key { get; init; } = "";          // 실제 폴더 경로
    public string Name { get; init; } = "";
    public int Depth { get; init; }
    public string? RootPath { get; init; }          // 사용자가 추가한 최상위 폴더면 그 경로
    public string? ParentKey { get; init; }
    public int Total { get; set; }                  // 이 폴더와 하위 폴더의 곡 수
    public int Own { get; set; }                    // 이 폴더 안에 바로 있는 곡 수
    public bool OwnOn { get; set; }                 // 이 폴더 안의 곡이 포함되어 있는지
    /// <summary>하위 폴더가 있고 자기 곡도 있을 때만, 이 폴더의 곡만 따로 켜고 끌 수 있다.</summary>
    public bool CanToggleOwn => Children.Count > 0 && Own > 0;
    /// <summary>이 폴더의 곡이 포함되면 앱 색(민트), 아니면 기본 글자색.</summary>
    public System.Windows.Media.Brush NameBrush =>
        (System.Windows.Media.Brush)Application.Current.FindResource(Own > 0 && OwnOn ? "LcdGreen" : "TextMain");
    public bool? State { get; set; }                // true 전부 켬, false 전부 끔, null 일부
    public List<FolderNode> Children { get; } = new();

    public bool IsRoot => RootPath != null;
    public Thickness IndentMargin => new(Depth * 18, 0, 0, 0);
    public Visibility RemoveVisibility => IsRoot ? Visibility.Visible : Visibility.Collapsed;
    public FontWeight Weight => IsRoot ? FontWeights.Bold : FontWeights.Normal;
    public string CountText => S.Songs(Total);

    public event PropertyChangedEventHandler? PropertyChanged;
    internal void NotifyState()
    {
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(State)));
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(OwnOn)));
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(NameBrush)));
    }

    public IEnumerable<FolderNode> Subtree()
    {
        yield return this;
        foreach (var c in Children)
            foreach (var n in c.Subtree())
                yield return n;
    }
}

/// <summary>
/// 어떤 폴더를 들을지의 선택 상태. 꺼 둔 폴더(Excluded)만 기억하고,
/// 새로 생긴 폴더는 상위 폴더의 상태를 따라간다.
/// </summary>
public sealed class Selection
{
    static readonly StringComparer Cmp = StringComparer.OrdinalIgnoreCase;
    readonly Settings st;

    public HashSet<string> Excluded { get; }
    public HashSet<string> Known { get; }
    public List<FolderNode> Roots { get; private set; } = new();
    public List<FolderNode> Tree { get; private set; } = new();     // 위에서 아래 순서로 펼친 목록
    Dictionary<string, FolderNode> byKey = new(Cmp);

    public IReadOnlyList<Preset> Presets => st.Presets;
    public string? Active => st.ActivePreset;

    public Selection(Settings st)
    {
        this.st = st;
        Excluded = new HashSet<string>(st.Excluded, Cmp);
        Known = new HashSet<string>(st.Known, Cmp);
    }

    public void Save()
    {
        st.Excluded = Excluded.ToList();
        st.Known = Known.ToList();
        st.Save();
    }

    static string RootName(string path)
    {
        var n = Path.GetFileName(path.TrimEnd('\\', '/'));
        return string.IsNullOrEmpty(n) ? path : n;
    }

    /// <summary>스캔 결과로 폴더 트리를 다시 만든다. 선택 상태가 바뀌었으면 true.</summary>
    public bool Rebuild(List<Track> scanned, List<string> roots)
    {
        var own = new Dictionary<string, int>(Cmp);
        var parent = new Dictionary<string, string?>(Cmp);
        foreach (var r in roots) parent[r] = null;

        foreach (var t in scanned)
        {
            own[t.FolderKey] = own.GetValueOrDefault(t.FolderKey) + 1;
            string? d = t.FolderKey;
            while (d != null && !parent.ContainsKey(d))
            {
                var p = Path.GetDirectoryName(d);
                parent[d] = Cmp.Equals(d, t.Root) ? null : p;
                d = parent[d];
            }
        }

        var kids = new Dictionary<string, List<string>>(Cmp);
        foreach (var (k, p) in parent)
            if (p != null)
            {
                if (!kids.TryGetValue(p, out var l)) kids[p] = l = new List<string>();
                l.Add(k);
            }

        var newRoots = new List<FolderNode>();
        var flat = new List<FolderNode>();
        var map = new Dictionary<string, FolderNode>(Cmp);

        FolderNode Make(string key, string? parentKey, int depth, string? rootPath)
        {
            var node = new FolderNode
            {
                Key = key,
                Name = rootPath != null ? RootName(key) : Path.GetFileName(key),
                Depth = depth,
                RootPath = rootPath,
                ParentKey = parentKey
            };
            flat.Add(node);
            map[key] = node;
            if (kids.TryGetValue(key, out var ks))
            {
                ks.Sort((a, b) => Library.Natural(Path.GetFileName(a), Path.GetFileName(b)));
                foreach (var c in ks) node.Children.Add(Make(c, key, depth + 1, null));
            }
            node.Own = own.GetValueOrDefault(key);
            node.Total = node.Own + node.Children.Sum(c => c.Total);
            return node;
        }

        foreach (var r in roots.Distinct(Cmp))
            newRoots.Add(Make(r, null, 0, r));

        // 새로 생긴 폴더는 상위 폴더가 꺼져 있으면 같이 꺼진다
        bool changed = false;
        foreach (var n in flat)
        {
            if (Known.Add(n.Key))
            {
                changed = true;
                if (n.ParentKey != null && Excluded.Contains(n.ParentKey)) Excluded.Add(n.Key);
            }
        }

        Roots = newRoots;
        Tree = flat;
        byKey = map;
        Recompute();
        return changed;
    }

    /// <summary>각 폴더의 체크 상태(전부/없음/일부)를 다시 계산한다.</summary>
    public void Recompute()
    {
        bool? Calc(FolderNode n)
        {
            n.OwnOn = !Excluded.Contains(n.Key);
            bool allOn = !Excluded.Contains(n.Key);
            bool allOff = Excluded.Contains(n.Key);
            foreach (var c in n.Children)
            {
                var s = Calc(c);
                if (s != true) allOn = false;
                if (s != false) allOff = false;
            }
            n.State = allOn ? true : allOff ? false : null;
            n.NotifyState();
            return n.State;
        }
        foreach (var r in Roots) Calc(r);
    }

    /// <summary>체크를 뒤집는다. 하위 폴더도 같이 따라간다. 켜졌는지와 영향받은 폴더를 돌려준다.</summary>
    public (bool check, List<string> affected) Toggle(string key)
    {
        if (!byKey.TryGetValue(key, out var node)) return (false, new List<string>());
        bool check = node.State != true;
        var affected = node.Subtree().Select(n => n.Key).ToList();
        if (check) Excluded.ExceptWith(affected); else Excluded.UnionWith(affected);
        st.ActivePreset = null;
        Recompute();
        Save();
        return (check, affected);
    }

    /// <summary>이 폴더 안의 곡만 켜고 끈다 (하위 폴더는 그대로). 하위 폴더가 있는 폴더에서만 동작한다.</summary>
    public bool ToggleOwn(string key)
    {
        if (!byKey.TryGetValue(key, out var node) || !node.CanToggleOwn) return false;
        if (!Excluded.Remove(key)) Excluded.Add(key);
        st.ActivePreset = null;
        Recompute();
        Save();
        return true;
    }

    /// <summary>화면 위쪽 요약용: 곡이 들어 있는 폴더 수(선택됨/전체).</summary>
    public (int selected, int total) FolderCounts()
    {
        int total = 0, sel = 0;
        foreach (var n in Tree)
            if (n.Own > 0) { total++; if (!Excluded.Contains(n.Key)) sel++; }
        return (sel, total);
    }

    /// <summary>이 폴더(와 하위 폴더)만 남기고 나머지는 전부 끈다.</summary>
    public List<string> Solo(string key)
    {
        if (!byKey.TryGetValue(key, out var node)) return new List<string>();
        var keep = node.Subtree().Select(n => n.Key).ToList();
        var keepSet = new HashSet<string>(keep, Cmp);
        foreach (var n in Tree)
            if (keepSet.Contains(n.Key)) Excluded.Remove(n.Key); else Excluded.Add(n.Key);
        st.ActivePreset = null;
        Recompute();
        Save();
        return keep;
    }

    // ---------- 저장한 조합 ----------

    public void SavePreset(string name)
    {
        name = name.Trim();
        if (name.Length == 0) return;
        st.Presets.RemoveAll(p => string.Equals(p.Name, name, StringComparison.OrdinalIgnoreCase));
        st.Presets.Add(new Preset
        {
            Name = name,
            On = Tree.Where(n => !Excluded.Contains(n.Key)).Select(n => n.Key).ToList(),
            Off = Tree.Where(n => Excluded.Contains(n.Key)).Select(n => n.Key).ToList()
        });
        st.ActivePreset = name;
        Save();
    }

    /// <summary>조합을 적용한다. 조합에 없던 새 폴더는 상위 폴더의 상태를 따른다.</summary>
    public void ApplyPreset(string name)
    {
        var p = st.Presets.FirstOrDefault(x => string.Equals(x.Name, name, StringComparison.OrdinalIgnoreCase));
        if (p == null) return;
        var on = new HashSet<string>(p.On, Cmp);
        var off = new HashSet<string>(p.Off, Cmp);
        foreach (var n in Tree)   // 위에서 아래 순서라 상위 폴더가 먼저 정해진다
        {
            bool exclude;
            if (off.Contains(n.Key)) exclude = true;
            else if (on.Contains(n.Key)) exclude = false;
            else exclude = n.ParentKey != null && Excluded.Contains(n.ParentKey);
            if (exclude) Excluded.Add(n.Key); else Excluded.Remove(n.Key);
        }
        st.ActivePreset = name;
        Recompute();
        Save();
    }

    public void DeletePreset(string name)
    {
        st.Presets.RemoveAll(p => string.Equals(p.Name, name, StringComparison.OrdinalIgnoreCase));
        if (string.Equals(st.ActivePreset, name, StringComparison.OrdinalIgnoreCase)) st.ActivePreset = null;
        Save();
    }

    /// <summary>제거한 최상위 폴더에 속한 기록을 지운다.</summary>
    public void ForgetRoot(string root)
    {
        bool Under(string k) => Cmp.Equals(k, root) ||
            k.StartsWith(root.TrimEnd('\\', '/') + "\\", StringComparison.OrdinalIgnoreCase);
        Excluded.RemoveWhere(Under);
        Known.RemoveWhere(Under);
        Save();
    }
}
