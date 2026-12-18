using System.Collections.Concurrent;
using System.IO;
using System.Text.Json;
using NAudio.Wave;
using TFile = TagLib.File;

namespace Fople;

public sealed class LoudInfo
{
    public long M { get; set; }          // 파일 수정 시각(바뀌면 다시 분석)
    public double L { get; set; }        // 곡 음량 (LUFS 비슷한 값, 클수록 큼)
    public bool Ok { get; set; } = true; // false면 분석 실패(다시 시도하지 않음)
}

/// <summary>곡마다 음량을 재서 저장하고, 큰 곡만 줄이는 보정값을 계산한다.</summary>
public static class Loudness
{
    /// <summary>기준 음량(-14 LUFS). 이보다 큰 곡만 줄인다 (키우지는 않음).</summary>
    public const double Target = -14.0;
    const double MaxSeconds = 240;

    static readonly ConcurrentDictionary<string, LoudInfo> db = Load();
    static string FileName => Path.Combine(Settings.Dir, "loud.json");

    static ConcurrentDictionary<string, LoudInfo> Load()
    {
        try
        {
            var f = Path.Combine(Settings.Dir, "loud.json");
            if (File.Exists(f))
            {
                var d = JsonSerializer.Deserialize<Dictionary<string, LoudInfo>>(File.ReadAllText(f));
                if (d != null) return new ConcurrentDictionary<string, LoudInfo>(d, StringComparer.OrdinalIgnoreCase);
            }
        }
        catch { }
        return new ConcurrentDictionary<string, LoudInfo>(StringComparer.OrdinalIgnoreCase);
    }

    public static void Save()
    {
        try
        {
            Settings.WriteAtomic(FileName, JsonSerializer.Serialize(db.ToArray().ToDictionary(k => k.Key, k => k.Value)));
        }
        catch { }
    }

    /// <summary>저장된 값이 있으면 곡에 곱할 배율(0~1)을, 없으면 null.</summary>
    public static double? GainFor(Track t)
    {
        if (!db.TryGetValue(t.FilePath, out var i) || i.M != t.Modified.Ticks) return null;
        return i.Ok ? GainFromLoudness(i.L) : 1.0;
    }

    public static bool Has(Track t) => db.TryGetValue(t.FilePath, out var i) && i.M == t.Modified.Ticks;

    public static double GainFromLoudness(double lufs) =>
        Math.Min(1.0, Math.Pow(10, (Target - lufs) / 20.0));

    /// <summary>곡 하나를 분석해 저장하고 배율을 돌려준다. 실패하면 1.0.</summary>
    public static double Analyze(Track t)
    {
        double? l = null;
        try { l = FromReplayGain(t.FilePath) ?? Measure(t.FilePath); } catch { }
        db[t.FilePath] = new LoudInfo { M = t.Modified.Ticks, L = l ?? 0, Ok = l.HasValue };
        return l.HasValue ? GainFromLoudness(l.Value) : 1.0;
    }

    /// <summary>파일 태그에 ReplayGain 값이 있으면 그것을 음량으로 환산한다 (기준 -18 LUFS).</summary>
    static double? FromReplayGain(string path)
    {
        try
        {
            using var f = TFile.Create(path, TagLib.ReadStyle.None);
            var g = f.Tag.ReplayGainTrackGain;
            if (!double.IsNaN(g) && g > -40 && g < 40) return -18.0 - g;
        }
        catch { }
        return null;
    }

    // ---------- 직접 측정 (ITU-R BS.1770 방식, 게이트 포함) ----------

    sealed class Biquad
    {
        readonly double b0, b1, b2, a1, a2;
        double z1, z2;
        public Biquad(double b0, double b1, double b2, double a1, double a2)
        { this.b0 = b0; this.b1 = b1; this.b2 = b2; this.a1 = a1; this.a2 = a2; }
        public double Process(double x)
        {
            double y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            return y;
        }
    }

    static Biquad Shelf(double fs)
    {
        double G = 4.0, Q = 1 / Math.Sqrt(2), fc = 1500;
        double K = Math.Tan(Math.PI * fc / fs), Vh = Math.Pow(10, G / 20), Vb = Math.Pow(Vh, 0.4996667741545416);
        double a0 = 1 + K / Q + K * K;
        return new Biquad((Vh + Vb * K / Q + K * K) / a0, 2 * (K * K - Vh) / a0, (Vh - Vb * K / Q + K * K) / a0,
                          2 * (K * K - 1) / a0, (1 - K / Q + K * K) / a0);
    }

    static Biquad HighPass(double fs)
    {
        double Q = 0.5003270373253953, fc = 38.13547087613982;
        double K = Math.Tan(Math.PI * fc / fs);
        double a0 = 1 + K / Q + K * K;
        return new Biquad(1, -2, 1, 2 * (K * K - 1) / a0, (1 - K / Q + K * K) / a0);
    }

    static double? Measure(string path)
    {
        var settings = new MediaFoundationReader.MediaFoundationReaderSettings { RequestFloatOutput = true };
        using var reader = new MediaFoundationReader(path, settings);
        var sp = reader.ToSampleProvider();
        int fs = sp.WaveFormat.SampleRate, ch = Math.Min(2, sp.WaveFormat.Channels), allCh = sp.WaveFormat.Channels;
        if (fs < 8000 || ch < 1) return null;

        var shelf = new Biquad[ch]; var hp = new Biquad[ch];
        for (int c = 0; c < ch; c++) { shelf[c] = Shelf(fs); hp[c] = HighPass(fs); }

        int block = fs * 4 / 10, step = fs / 5;          // 400ms 블록, 200ms 간격
        var ring = new double[block];                    // 프레임별 (채널 합) 에너지
        int ringPos = 0, filled = 0, sinceLast = 0;
        var blocks = new List<double>();
        long maxFrames = (long)(MaxSeconds * fs), frames = 0;

        var buf = new float[fs / 2 * allCh];
        int n;
        while (frames < maxFrames && (n = sp.Read(buf, 0, buf.Length)) > 0)
        {
            for (int i = 0; i + allCh <= n; i += allCh)
            {
                double e = 0;
                for (int c = 0; c < ch; c++)
                {
                    double y = hp[c].Process(shelf[c].Process(buf[i + c]));
                    e += y * y;
                }
                ring[ringPos] = e;
                ringPos = (ringPos + 1) % block;
                frames++;
                if (filled < block) filled++;
                if (filled == block && ++sinceLast >= step)
                {
                    sinceLast = 0;
                    double s = 0;
                    for (int k = 0; k < block; k++) s += ring[k];
                    blocks.Add(s / block);
                }
            }
        }
        if (blocks.Count == 0) return null;

        static double Lk(double z) => -0.691 + 10 * Math.Log10(z);
        var above = blocks.Where(z => z > 0 && Lk(z) > -70).ToList();
        if (above.Count == 0) return null;
        double rel = Lk(above.Average()) - 10;
        var gated = above.Where(z => Lk(z) > rel).ToList();
        if (gated.Count == 0) gated = above;
        return Lk(gated.Average());
    }
}
