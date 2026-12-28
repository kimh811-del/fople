using System.ComponentModel;
using System.Windows;
using System.Windows.Media;

namespace Fople;

/// <summary>앱 이름. 바꾸려면 여기와 Fople.csproj만 고치면 된다.</summary>
public static class AppInfo
{
    public const string Name = "FOPLE";
}

/// <summary>
/// 목록 썸네일 보관소. 최근에 본 것만 정해진 개수까지 기억해서(LRU) 곡이 아무리 많아도
/// 메모리가 계속 늘지 않는다. 읽기는 뒤에서 2개씩, 가장 최근에 화면에 나타난 줄부터 처리한다.
/// </summary>
public static class Thumbs
{
    const int Capacity = 200;     // 기억해 둘 썸네일 수 (약 4MB)
    const int MaxQueue = 60;      // 빠르게 스크롤할 때 밀린 요청은 오래된 것부터 버린다

    static readonly object L = new();
    static readonly Dictionary<string, LinkedListNode<(string key, ImageBrush? brush)>> map = new(StringComparer.OrdinalIgnoreCase);
    static readonly LinkedList<(string key, ImageBrush? brush)> lru = new();
    static readonly LinkedList<string> queue = new();   // 앞쪽이 가장 최근 요청
    static readonly Dictionary<string, List<Track>> waiting = new(StringComparer.OrdinalIgnoreCase);
    static int workers;
    static int loadedSinceTrim;

    public static bool TryGet(string path, out ImageBrush? brush)
    {
        lock (L)
        {
            if (map.TryGetValue(path, out var node))
            {
                lru.Remove(node);
                lru.AddFirst(node);
                brush = node.Value.brush;
                return true;
            }
        }
        brush = null;
        return false;
    }

    public static void Request(Track t)
    {
        lock (L)
        {
            if (waiting.TryGetValue(t.FilePath, out var list)) { list.Add(t); return; }
            waiting[t.FilePath] = new List<Track> { t };
            queue.AddFirst(t.FilePath);
            while (queue.Count > MaxQueue)
            {
                waiting.Remove(queue.Last!.Value);
                queue.RemoveLast();
            }
            if (workers < 2)
            {
                workers++;
                Task.Run(Work);
            }
        }
    }

    static void Work()
    {
        while (true)
        {
            string path;
            lock (L)
            {
                if (queue.Count == 0)
                {
                    workers--;
                    return;
                }
                path = queue.First!.Value;
                queue.RemoveFirst();
            }

            ImageBrush? brush = null;
            try
            {
                var img = Library.LoadThumb(path);
                if (img != null)
                {
                    brush = new ImageBrush(img) { Stretch = Stretch.UniformToFill };
                    brush.Freeze();
                }
            }
            catch { }

            List<Track>? who;
            lock (L)
            {
                var node = new LinkedListNode<(string, ImageBrush?)>((path, brush));
                if (map.Remove(path, out var old)) lru.Remove(old);
                map[path] = node;
                lru.AddFirst(node);
                while (lru.Count > Capacity)
                {
                    map.Remove(lru.Last!.Value.key);
                    lru.RemoveLast();
                }
                waiting.Remove(path, out who);
                loadedSinceTrim++;
            }
            if (brush != null && who != null)
                Application.Current?.Dispatcher.BeginInvoke(() => { foreach (var t in who) t.NotifyThumb(); });
        }
    }
}

public abstract class Row { }

public sealed class HeaderRow : Row
{
    public string Key { get; init; } = "";
    public string Name { get; init; } = "";
    public int Count { get; init; }
    public bool Folded { get; init; }
    public string Arrow => Folded ? "▸" : "▾";
}

public sealed class Track : Row, INotifyPropertyChanged
{
    public string FilePath { get; init; } = "";
    public string Folder { get; init; } = "";      // 화면에 보이는 폴더 이름 (루트/하위/...)
    public string FolderKey { get; init; } = "";   // 접기 상태를 기억하는 키 (실제 폴더 경로)
    public DateTime Modified { get; init; }
    public string Root { get; init; } = "";        // 사용자가 추가한 최상위 폴더

    /// <summary>
    /// 목록에 보이는 작은 커버. 줄이 화면에 나타날 때 읽기를 요청하고, 곡 객체는 그림을 붙잡고 있지 않는다.
    /// </summary>
    public ImageBrush? ThumbBrush
    {
        get
        {
            if (Thumbs.TryGet(FilePath, out var b)) return b;
            Thumbs.Request(this);
            return null;
        }
    }

    internal void NotifyThumb() => Raise(nameof(ThumbBrush));

    string _title = "";
    string _artist = "";
    int _no;
    bool _playing;
    bool _excluded;
    bool _showFolderSub;

    public string Title { get => _title; set { _title = value; Raise(nameof(Title)); Raise(nameof(Display)); } }
    public string Artist { get => _artist; set { _artist = value; Raise(nameof(Artist)); Raise(nameof(Display)); Raise(nameof(HasArtist)); Raise(nameof(Subtitle)); Raise(nameof(HasSubtitle)); } }
    public int No { get => _no; set { _no = value; Raise(nameof(DisplayNo)); } }
    public bool Playing { get => _playing; set { _playing = value; Raise(nameof(Playing)); Raise(nameof(DisplayNo)); } }
    public bool Excluded { get => _excluded; set { _excluded = value; Raise(nameof(Excluded)); } }
    public bool ShowFolderSub { get => _showFolderSub; set { if (_showFolderSub != value) { _showFolderSub = value; Raise(nameof(Subtitle)); Raise(nameof(HasSubtitle)); } } }

    public string DisplayNo => Playing ? "▶" : _no.ToString();
    public bool HasArtist => !string.IsNullOrWhiteSpace(_artist);
    public string Subtitle => HasArtist ? _artist : (_showFolderSub ? Folder : "");
    public bool HasSubtitle => !string.IsNullOrWhiteSpace(Subtitle);
    /// <summary>"제목 - 아티스트" (아티스트가 없으면 제목만)</summary>
    public string Display => HasArtist ? $"{_title} - {_artist}" : _title;

    public event PropertyChangedEventHandler? PropertyChanged;
    void Raise(string n) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(n));
}
