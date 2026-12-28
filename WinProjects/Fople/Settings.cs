using System.IO;
using System.Text.Json;

namespace Fople;

/// <summary>저장해 둔 폴더 선택 조합. On/Off는 폴더 경로 목록.</summary>
public sealed class Preset
{
    public string Name { get; set; } = "";
    public List<string> On { get; set; } = new();
    public List<string> Off { get; set; } = new();
}

/// <summary>
/// 재생 순서와 이번 바퀴에서 들은 곡 (%AppData%\Fople\order.json).
/// 곡 수가 많으면 커지므로 설정 파일과 따로 두고, 곡이 바뀔 때만 쓴다.
/// </summary>
public sealed class OrderState
{
    public bool Shuffle { get; set; }
    public List<string> Played { get; set; } = new();
    public List<string>? Order { get; set; }
}

public static class OrderStore
{
    static readonly object SaveLock = new();
    static string File_ => Path.Combine(Settings.Dir, "order.json");

    public static OrderState? Load()
    {
        try
        {
            if (File.Exists(File_))
                return JsonSerializer.Deserialize<OrderState>(File.ReadAllText(File_));
        }
        catch { }
        return null;
    }

    public static void Save(bool shuffle, IEnumerable<string> played, IEnumerable<string>? order)
    {
        var s = new OrderState { Shuffle = shuffle, Played = played.ToList(), Order = order?.ToList() };
        Task.Run(() =>
        {
            lock (SaveLock)
            {
                try { Settings.WriteAtomic(File_, JsonSerializer.Serialize(s)); }
                catch { }
            }
        });
    }
}

/// <summary>저장되는 설정 (%AppData%\Fople\settings.json).</summary>
public sealed class Settings
{
    public List<string> Folders { get; set; } = new();
    public string? LastPath { get; set; }
    public double LastPos { get; set; }
    public bool Shuffle { get; set; }
    public int Repeat { get; set; }          // 0 끔, 1 전체 반복, 2 한 곡 반복
    public double Volume { get; set; } = 0.8;
    public bool Normalize { get; set; } = false;  // 곡마다 음량 맞춤 (기본 꺼짐)
    public bool SortByDate { get; set; } = false; // 최신 파일순 정렬 (기본 이름순)
    public bool ShowHeaders { get; set; } = true; // 폴더별로 구분 표시
    public int SleepMinutes { get; set; } = 30;   // 취침 타이머 마지막 설정 시간(분), 동작은 1회성
    public List<string> Collapsed { get; set; } = new();

    // 폴더 선택: 꺼 둔 폴더 / 이미 본 적 있는 폴더 / 저장한 조합
    public List<string> Excluded { get; set; } = new();
    public List<string> ExcludedTracks { get; set; } = new();
    public List<string> Known { get; set; } = new();
    public List<Preset> Presets { get; set; } = new();
    public string? ActivePreset { get; set; }

    /// <summary>설정 저장 폴더. 환경변수 FOPLE_DATA가 있으면 그곳을 쓴다 (테스트용).</summary>
    public static string Dir =>
        Environment.GetEnvironmentVariable("FOPLE_DATA") is { Length: > 0 } d
            ? d
            : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "Fople");

    static string File_ => Path.Combine(Dir, "settings.json");

    public static Settings Load()
    {
        try
        {
            if (File.Exists(File_))
                return JsonSerializer.Deserialize<Settings>(File.ReadAllText(File_)) ?? new Settings();
        }
        catch { }
        return new Settings();
    }

    public static void WriteAtomic(string path, string content)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, content);
        File.Move(tmp, path, overwrite: true);
    }

    public void Save()
    {
        try
        {
            WriteAtomic(File_, JsonSerializer.Serialize(this));
        }
        catch { }
    }
}
