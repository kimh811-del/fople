using System.Collections.Concurrent;
using System.IO;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Windows.Media.Imaging;
using TFile = TagLib.File;

namespace Fople;

public sealed class TagInfo
{
    public string T { get; set; } = "";
    public string A { get; set; } = "";
    public long M { get; set; }
}

/// <summary>폴더 스캔, 태그·커버 읽기.</summary>
public static class Library
{
    static readonly HashSet<string> Ext = new(StringComparer.OrdinalIgnoreCase)
        { ".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma" };
    static readonly string[] CoverNames = { "cover", "folder", "front", "album", "albumart" };
    static readonly string[] ImgExt = { ".jpg", ".jpeg", ".png" };

    [DllImport("shlwapi.dll", CharSet = CharSet.Unicode)]
    static extern int StrCmpLogicalW(string a, string b);

    /// <summary>윈도우 탐색기와 같은 자연 정렬 (2 &lt; 10).</summary>
    public static int Natural(string a, string b) => StrCmpLogicalW(a, b);

    /// <summary>선택한 폴더들을 하위 폴더까지 훑어 음악 파일 목록을 만든다.</summary>
    public static List<Track> Scan(IEnumerable<string> roots)
    {
        var result = new List<Track>();
        var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var opts = new EnumerationOptions
        {
            RecurseSubdirectories = true,
            IgnoreInaccessible = true,
            AttributesToSkip = FileAttributes.Hidden | FileAttributes.System
        };

        foreach (var root in roots)
        {
            try
            {
                if (!Directory.Exists(root)) continue;
                var di = new DirectoryInfo(root);
                var rootName = di.Name;
                if (string.IsNullOrEmpty(rootName) || rootName.EndsWith('\\')) rootName = root.TrimEnd('\\', '/');

                var part = new List<Track>();
                foreach (var fi in di.EnumerateFiles("*", opts))
                {
                    if (!Ext.Contains(fi.Extension)) continue;
                    var dir = fi.DirectoryName ?? root;
                    var rel = Path.GetRelativePath(root, dir);
                    if (rel == ".") rel = "";
                    if (rel.Length > 0 && rel.Split('\\', '/').Any(s => s.StartsWith('.'))) continue;
                    if (!seen.Add(fi.FullName)) continue;

                    part.Add(new Track
                    {
                        FilePath = fi.FullName,
                        Folder = rel.Length == 0 ? rootName : rootName + "/" + rel.Replace('\\', '/'),
                        FolderKey = dir,
                        Root = root,
                        Modified = fi.LastWriteTimeUtc,
                        Title = Path.GetFileNameWithoutExtension(fi.Name)
                    });
                }
                part.Sort((a, b) =>
                {
                    int c = Natural(a.Folder, b.Folder);
                    return c != 0 ? c : Natural(Path.GetFileName(a.FilePath), Path.GetFileName(b.FilePath));
                });
                result.AddRange(part);
            }
            catch { }
        }
        return result;
    }

    /// <summary>목록이 바뀌었는지 빨리 비교하기 위한 값.</summary>
    public static string Signature(List<Track> l)
    {
        var h = new HashCode();
        foreach (var t in l) { h.Add(t.FilePath); h.Add(t.Modified.Ticks); }
        return $"{l.Count}:{h.ToHashCode()}";
    }

    // ---------- 태그 ----------

    public static (string title, string artist) ReadTag(string path)
    {
        try
        {
            using var f = TFile.Create(path, TagLib.ReadStyle.None);
            var tag = f.Tag;
            var artist = tag.FirstPerformer;
            if (string.IsNullOrWhiteSpace(artist)) artist = tag.FirstAlbumArtist;
            return ((tag.Title ?? "").Trim(), (artist ?? "").Trim());
        }
        catch { return ("", ""); }
    }

    static string TagFile => Path.Combine(Settings.Dir, "tags.json");

    public static ConcurrentDictionary<string, TagInfo> LoadTags()
    {
        try
        {
            if (File.Exists(TagFile))
            {
                var d = JsonSerializer.Deserialize<Dictionary<string, TagInfo>>(File.ReadAllText(TagFile));
                if (d != null)
                    return new ConcurrentDictionary<string, TagInfo>(d, StringComparer.OrdinalIgnoreCase);
            }
        }
        catch { }
        return new ConcurrentDictionary<string, TagInfo>(StringComparer.OrdinalIgnoreCase);
    }

    public static void SaveTags(ConcurrentDictionary<string, TagInfo> tags)
    {
        try
        {
            Settings.WriteAtomic(TagFile, JsonSerializer.Serialize(tags.ToArray().ToDictionary(k => k.Key, k => k.Value)));
        }
        catch { }
    }

    // ---------- 커버 ----------

    /// <summary>곡에 들어 있는 앨범아트 → 폴더의 cover.jpg 등 순서로 찾는다.</summary>
    public static BitmapSource? LoadCover(string path)
    {
        try
        {
            using var f = TFile.Create(path, TagLib.ReadStyle.None);
            var pic = f.Tag.Pictures.FirstOrDefault();
            if (pic != null)
            {
                var d = Decode(pic.Data.Data);
                if (d != null) return d;
            }
        }
        catch { }

        try
        {
            var dir = Path.GetDirectoryName(path);
            if (dir != null)
                foreach (var n in CoverNames)
                    foreach (var e in ImgExt)
                    {
                        var p = Path.Combine(dir, n + e);
                        if (File.Exists(p)) return Decode(File.ReadAllBytes(p));
                    }
        }
        catch { }
        return null;
    }

    static readonly ConcurrentDictionary<string, BitmapSource?> folderThumbs = new(StringComparer.OrdinalIgnoreCase);

    /// <summary>목록용 작은 썸네일 (곡 안의 앨범아트 → 폴더의 cover.jpg 순서).</summary>
    public static BitmapSource? LoadThumb(string path)
    {
        const int Size = 72;   // 목록에서 46 크기로 보인다 (화면 배율 150%까지 선명)
        try
        {
            using var f = TFile.Create(path, TagLib.ReadStyle.None);
            var pic = f.Tag.Pictures.FirstOrDefault();
            if (pic != null)
            {
                var d = Decode(pic.Data.Data, Size);
                if (d != null) return d;
            }
        }
        catch { }

        var dir = Path.GetDirectoryName(path);
        if (dir == null) return null;
        if (folderThumbs.Count > 200) folderThumbs.Clear();
        return folderThumbs.GetOrAdd(dir, dd =>
        {
            try
            {
                foreach (var n in CoverNames)
                    foreach (var e in ImgExt)
                    {
                        var p = Path.Combine(dd, n + e);
                        if (File.Exists(p)) return Decode(File.ReadAllBytes(p), Size);
                    }
            }
            catch { }
            return null;
        });
    }

    /// <summary>경로를 비교하기 쉬운 형태로 정리한다 (끝의 \ 제거, 드라이브 루트는 유지).</summary>
    public static string NormRoot(string p)
    {
        var full = Path.GetFullPath(p);
        var root = Path.GetPathRoot(full);
        return string.Equals(full, root, StringComparison.OrdinalIgnoreCase)
            ? full
            : Path.TrimEndingDirectorySeparator(full);
    }

    // 창 폭이 480으로 고정이라 가운데 커버는 가로 432 이하로만 보인다 (화면 배율 200%까지 선명하도록 960)
    static BitmapSource? Decode(byte[] bytes, int maxWidth = 960)
    {
        try
        {
            var bi = new BitmapImage();
            using var ms = new MemoryStream(bytes);
            bi.BeginInit();
            bi.CacheOption = BitmapCacheOption.OnLoad;
            bi.DecodePixelWidth = maxWidth;
            bi.StreamSource = ms;
            bi.EndInit();

            // BitmapImage는 원본 파일 데이터(JPEG 전체)를 계속 붙잡고 있으므로,
            // 줄인 픽셀만 새 그림으로 복사해서 원본은 바로 놓아준다.
            var conv = new FormatConvertedBitmap(bi, System.Windows.Media.PixelFormats.Pbgra32, null, 0);
            int w = conv.PixelWidth, h = conv.PixelHeight, stride = w * 4;
            var px = new byte[stride * h];
            conv.CopyPixels(px, stride, 0);
            var copy = BitmapSource.Create(w, h, 96, 96, System.Windows.Media.PixelFormats.Pbgra32, null, px, stride);
            copy.Freeze();
            return copy;
        }
        catch { return null; }
    }
}
