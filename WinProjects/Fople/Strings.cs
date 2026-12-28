using System.Globalization;

namespace Fople;

/// <summary>윈도우 표시 언어가 한국어면 한글, 아니면 영어.</summary>
public static class S
{
    // 윈도우 표시 언어가 한국어면 한글, 그 외에는 영어. (환경변수 FOPLE_LANG=en/ko 로 강제 지정 가능: 테스트용)
    static readonly bool Ko =
        (Environment.GetEnvironmentVariable("FOPLE_LANG") is { Length: > 0 } forced
            ? forced
            : CultureInfo.CurrentUICulture.TwoLetterISOLanguageName) == "ko";
    static string T(string ko, string en) => Ko ? ko : en;

    public static string FolderList => T("폴더 목록", "Folders");
    public static string AddFolderPrompt => T("폴더를 추가해 주세요", "Add a music folder");
    public static string NoMusic => T("음악 파일이 없어요", "No music files found");
    public static string StatusNoFolder => T("폴더를 추가해 주세요", "Add a folder to start");
    /// <summary>위쪽 요약. 전부 선택이면 "폴더 10개 · 1120곡", 일부면 "폴더 4/11 · 185/1120곡".</summary>
    public static string Status(int selF, int totF, int selT, int totT)
    {
        bool all = selF == totF && selT == totT;
        if (Ko)
            return all ? $"폴더 {totF}개 · {totT}곡" : $"폴더 {selF}/{totF} · {selT}/{totT}곡";
        return all
            ? $"{totF} {(totF == 1 ? "folder" : "folders")} · {totT} {(totT == 1 ? "track" : "tracks")}"
            : $"{selF}/{totF} folders · {selT}/{totT} tracks";
    }
    public static string FoldAll => T("▸ 전체 접기", "▸ Fold all");
    public static string UnfoldAll => T("▾ 전체 펴기", "▾ Unfold all");
    public static string HideList => T("✕ 목록 숨기기", "✕ Hide list");
    public static string HiddenHint => T("화면을 클릭하면 목록이 나와요", "Click the screen to show the list");
    public static string Add => T("+ 폴더 추가", "+ Add folder");
    public static string Remove => T("제거", "Remove");
    public static string Close => T("닫기", "Close");
    public static string NoFolders => T("추가된 폴더가 없어요", "No folders yet");
    public static string Songs(int n) => Ko ? $"{n}곡" : $"{n} {(n == 1 ? "track" : "tracks")}";
    public static string SaveCombo => T("조합 저장", "Save combo");
    public static string PresetNameTitle => T("조합 이름", "Combo name");
    public static string PresetNameHint => T("예: 출근길, 잔잔한 곡", "e.g. Commute, Chill");
    public static string Save => T("저장", "Save");
    public static string Cancel => T("취소", "Cancel");
    public static string Delete => T("삭제", "Delete");
    public static string DeletePresetMsg(string n) => Ko ? $"'{n}' 조합을 삭제할까요?" : $"Delete the combo '{n}'?";
    public static string TreeHint => T("클릭: 선택/해제 · 우클릭: 이 폴더만 듣기 · 길게 누르기: 이 폴더의 곡만 켜고 끄기(하위 폴더가 있을 때). 이름이 민트색이면 이 폴더의 곡이 포함돼요",
        "Click: toggle · Right-click: only this folder · Hold: toggle this folder's own songs (when it has subfolders). A mint name means its songs are included");
    public static string Reading => T("폴더를 읽는 중...", "Reading folders...");
    public static string Minimize => T("최소화", "Minimize");
    public static string TrayOpen => T("열기", "Open");
    public static string TrayPlayPause => T("재생 / 일시정지", "Play / Pause");
    public static string TrayNext => T("다음 곡", "Next");
    public static string TrayPrev => T("이전 곡", "Previous");
    public static string TrayNormalize => T("음량 맞춤 (곡마다 소리 크기 고르게)", "Even out volume between songs");
    public static string TrayExit => T("종료", "Exit");
    public static string Volume(int pct) => Ko ? $"볼륨 {pct}%" : $"Volume {pct}%";
    public static string TrackMenuTitle => T("곡 설정", "Track options");
    public static string ExcludeTrack => T("이 곡 재생에서 제외", "Exclude from playback");
    public static string IncludeTrack => T("제외 해제 (다시 듣기)", "Include in playback");
    public static string ExcludedTracksBtn(int n) => Ko ? $"제외된 곡 ({n})" : $"Excluded ({n})";
    public static string ExcludedTracksTitle => T("제외된 곡", "Excluded tracks");
    public static string NoExcludedTracks => T("제외된 곡이 없어요", "No excluded tracks");
    public static string Restore => T("복원", "Restore");
    public static string RestoreAll => T("모두 복원", "Restore all");
    public static string SleepTimer => T("취침 타이머", "Sleep timer");
    public static string SleepStart => T("타이머 켜기", "Start timer");
    public static string SleepCancel => T("타이머 끄기", "Cancel timer");
    public static string SleepExtend => T("+10분", "+10 min");
    public static string SleepHours => T("시간", "h");
    public static string SleepMinutes => T("분", "m");
    public static string SleepHint => T("시간이 지나면 서서히 줄어든 뒤 일시정지됩니다 (1회성)", "Fades out and pauses when time is up (one-shot)");
    public static string SleepPresetMin(int m) => Ko ? $"{m}분" : $"{m}m";
    public static string SleepPresetHr(int h) => Ko ? $"{h}시간" : $"{h}h";
    public static string Settings => T("설정", "Settings");
    public static string Sort => T("정렬", "Sort");
    public static string SortName => T("이름순", "By name");
    public static string SortNewest => T("최신 파일순", "Newest first");
    public static string GroupByFolder => T("폴더별로 구분 표시", "Group by folder");
}
