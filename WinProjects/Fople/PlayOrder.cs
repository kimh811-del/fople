namespace Fople;

/// <summary>
/// 재생 순서와 "이번 바퀴에서 들은 곡" 기록.
/// 섞기 모드에서는 Order = (들은 곡 Played) + (아직 안 들은 곡, 섞인 순서) 이고,
/// 곡을 고르거나 폴더가 바뀌거나 섞기를 껐다 켜도 Played는 지우지 않는다. 바퀴가 끝나야 새로 시작한다.
/// 경로(string)만 다뤄서 화면 없이 시험할 수 있다.
/// </summary>
public sealed class PlayOrder
{
    static readonly StringComparer C = StringComparer.OrdinalIgnoreCase;
    readonly Random rng;

    public PlayOrder(Random? rng = null) { this.rng = rng ?? new Random(); }

    public bool Shuffle { get; private set; }
    public List<string> Order { get; private set; } = new();
    /// <summary>이번 바퀴에서 들은 곡(재생한 순서).</summary>
    public List<string> Played { get; private set; } = new();
    public int Pos { get; private set; } = -1;

    public string? Current => Pos >= 0 && Pos < Order.Count ? Order[Pos] : null;
    public bool HasNext => Pos + 1 < Order.Count;

    // ───── 시작·복원 ─────

    /// <summary>
    /// 처음 불러오거나 저장해 둔 상태를 복원한다. played/savedOrder는 저장된 값(없으면 null).
    /// current가 있으면 그 곡을 지금 곡으로 삼는다.
    /// </summary>
    public void Restore(IReadOnlyList<string> all, bool shuffle, IEnumerable<string>? played,
                        IEnumerable<string>? savedOrder, string? current)
    {
        Shuffle = shuffle;
        var set = new HashSet<string>(all, C);
        Played = Distinct(played, set);
        var prev = Distinct(savedOrder, set);
        if (current != null && set.Contains(current) && !Played.Contains(current, C)) Played.Add(current);
        if (shuffle)
        {
            // 저장된 순서가 있으면 안 들은 곡의 순서를 이어 가고, 없거나 새 곡이 있으면 섞어 넣는다
            var head = new HashSet<string>(Played, C);
            var rest = prev.Where(p => !head.Contains(p)).ToList();
            var known = new HashSet<string>(prev, C);
            var fresh = all.Where(p => !head.Contains(p) && !known.Contains(p)).ToList();
            if (prev.Count == 0) rest = Shuffled(fresh);
            else foreach (var p in fresh) rest.Insert(rng.Next(rest.Count + 1), p);
            Order = Played.Concat(rest).ToList();
        }
        else Order = all.ToList();
        Pos = current == null ? -1 : Order.FindIndex(p => C.Equals(p, current));
    }

    // ───── 이동 ─────

    /// <summary>순서의 newPos 번째 곡으로 간다(다음/이전/자동 넘김). 안 들은 곡이면 들은 곡에 넣는다.</summary>
    public void Navigate(int newPos)
    {
        if (newPos < 0 || newPos >= Order.Count) return;
        Touch(Order[newPos], moveToEndIfPlayed: !Shuffle);
    }

    /// <summary>목록에서 곡을 직접 골랐을 때. 그 곡을 지금 곡으로 하고, 순서의 나머지와 들은 기록은 그대로 둔다.</summary>
    public void Select(string path)
    {
        if (!Order.Contains(path, C)) return;
        Touch(path, moveToEndIfPlayed: true);
    }

    void Touch(string path, bool moveToEndIfPlayed)
    {
        int i = Played.FindIndex(p => C.Equals(p, path));
        if (i < 0) Played.Add(path);
        else if (moveToEndIfPlayed) { Played.RemoveAt(i); Played.Add(path); }
        Normalize();
        Pos = Order.FindIndex(p => C.Equals(p, path));
    }

    /// <summary>섞기 모드에서 Order가 (Played)+(나머지) 모양을 유지하게 맞춘다.</summary>
    void Normalize()
    {
        if (!Shuffle) return;
        var head = new HashSet<string>(Played, C);
        Order = Played.Concat(Order.Where(p => !head.Contains(p))).ToList();
    }

    // ───── 순서가 바뀌는 경우 ─────

    /// <summary>섞기 버튼. 들은 곡은 그대로 두고, 안 들은 곡만 새로 섞는다(끄면 목록 순서).</summary>
    public void SetShuffle(IReadOnlyList<string> all, bool on)
    {
        var cur = Current;
        Shuffle = on;
        if (on)
        {
            var set = new HashSet<string>(all, C);
            Played = Played.Where(set.Contains).ToList();
            if (cur != null && set.Contains(cur) && !Played.Contains(cur, C)) Played.Add(cur);
            var head = new HashSet<string>(Played, C);
            Order = Played.Concat(Shuffled(all.Where(p => !head.Contains(p)).ToList())).ToList();
        }
        else Order = all.ToList();
        Pos = cur == null ? -1 : Order.FindIndex(p => C.Equals(p, cur));
    }

    /// <summary>폴더를 더하거나 빼서 곡 목록이 바뀌었을 때. 순서와 기록은 유지하고 새 곡만 안 들은 곡 사이에 섞어 넣는다.</summary>
    public void UpdateLibrary(IReadOnlyList<string> all)
    {
        var cur = Current;
        var set = new HashSet<string>(all, C);
        var old = new HashSet<string>(Order, C);
        Played = Played.Where(set.Contains).ToList();
        if (Shuffle)
        {
            var head = new HashSet<string>(Played, C);
            var rest = Order.Where(p => set.Contains(p) && !head.Contains(p)).ToList();
            foreach (var p in all.Where(p => !old.Contains(p)))
                rest.Insert(rng.Next(rest.Count + 1), p);
            Order = Played.Concat(rest).ToList();
        }
        else Order = all.ToList();
        Pos = cur == null ? -1 : Order.FindIndex(p => C.Equals(p, cur));
    }

    /// <summary>한 바퀴가 끝나 전체 반복으로 새 바퀴를 시작한다. 기록을 지우고 처음부터 새로 만든다.</summary>
    public void NewRound(IReadOnlyList<string> all)
    {
        var cur = Current;
        Played = new List<string>();
        var list = Shuffle ? Shuffled(all.ToList()) : all.ToList();
        if (Shuffle && cur != null && list.Count > 1 && C.Equals(list[0], cur))
        {
            int k = rng.Next(1, list.Count);
            (list[0], list[k]) = (list[k], list[0]);
        }
        Order = list;
        Pos = -1;
    }

    List<string> Shuffled(List<string> list)
    {
        for (int i = list.Count - 1; i > 0; i--)
        {
            int j = rng.Next(i + 1);
            (list[i], list[j]) = (list[j], list[i]);
        }
        return list;
    }

    static List<string> Distinct(IEnumerable<string>? src, HashSet<string> allowed)
    {
        var seen = new HashSet<string>(C);
        var r = new List<string>();
        if (src != null)
            foreach (var p in src)
                if (allowed.Contains(p) && seen.Add(p)) r.Add(p);
        return r;
    }
}
