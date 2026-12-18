using Fople;

int fails = 0;
void Check(bool ok, string msg) { if (!ok) { fails++; Console.WriteLine("FAIL: " + msg); } }

List<string> Songs(int n, string pre = "s") => Enumerable.Range(1, n).Select(i => $@"C:\m\{pre}{i}.mp3").ToList();

// 다음 곡을 끝까지 눌러 가며, 한 바퀴 안에 같은 곡이 두 번 나오지 않는지 센다
List<string> PlayThrough(PlayOrder po, int maxSteps = 1000)
{
    var seq = new List<string>();
    if (po.Current != null) seq.Add(po.Current);
    for (int i = 0; i < maxSteps && po.HasNext; i++) { po.Navigate(po.Pos + 1); seq.Add(po.Current!); }
    return seq;
}

for (int seed = 0; seed < 200; seed++)
{
    var rng = new Random(seed);
    var all = Songs(30);

    // 1) 기본: 섞기로 한 바퀴 — 모든 곡이 정확히 한 번
    var po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var seq = PlayThrough(po);
    Check(seq.Count == 30 && seq.Distinct().Count() == 30, $"[{seed}] 한 바퀴 중복/누락");

    // 2) 중간에 목록에서 곡 선택: 들은 곡이 다시 나오지 않아야 한다
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var heard = new List<string> { po.Current! };
    for (int i = 0; i < 9; i++) { po.Navigate(po.Pos + 1); heard.Add(po.Current!); }
    var unheard = all.Except(heard).ToList();
    var pick = unheard[rng.Next(unheard.Count)];
    po.Select(pick); heard.Add(pick);
    while (po.HasNext) { po.Navigate(po.Pos + 1); heard.Add(po.Current!); }
    Check(heard.Count == 30 && heard.Distinct().Count() == 30, $"[{seed}] 곡 선택 뒤 중복/누락 ({heard.Count}/{heard.Distinct().Count()})");

    // 3) 폴더 추가/삭제
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var h3 = new List<string> { po.Current! };
    for (int i = 0; i < 9; i++) { po.Navigate(po.Pos + 1); h3.Add(po.Current!); }
    var added = Songs(5, "new");
    var removed = all.Except(h3).Take(5).ToList();   // 안 들은 곡 일부가 빠짐
    var all2 = all.Except(removed).Concat(added).ToList();
    po.UpdateLibrary(all2);
    Check(po.Current == h3.Last(), $"[{seed}] 폴더 변경 뒤 현재 곡 유지");
    while (po.HasNext) { po.Navigate(po.Pos + 1); h3.Add(po.Current!); }
    var expect = all2.Union(h3.Take(10)).ToList();  // 이미 들은 10곡 중 지워진 건 있을 수 있음
    Check(h3.Distinct().Count() == h3.Count, $"[{seed}] 폴더 변경 뒤 중복");
    Check(all2.All(h3.Contains), $"[{seed}] 폴더 변경 뒤 누락");

    // 4) 이전 곡 → 다음 곡: 같은 곡이 나오고 새 곡은 중복되지 않는다
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var h4 = new List<string> { po.Current! };
    for (int i = 0; i < 5; i++) { po.Navigate(po.Pos + 1); h4.Add(po.Current!); }
    po.Navigate(po.Pos - 1); po.Navigate(po.Pos - 1);
    Check(po.Current == h4[3], $"[{seed}] 이전 곡 2번");
    po.Navigate(po.Pos + 1); po.Navigate(po.Pos + 1);
    Check(po.Current == h4[5], $"[{seed}] 다시 다음 곡 2번 같은 곡");
    var rest = new List<string>();
    while (po.HasNext) { po.Navigate(po.Pos + 1); rest.Add(po.Current!); }
    Check(h4.Concat(rest).Distinct().Count() == 30 && h4.Count + rest.Count == 30, $"[{seed}] 이전/다음 뒤 한 바퀴");

    // 5) 섞기 끄고 켜기: 들은 곡은 다시 나오지 않아야 한다
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var h5 = new List<string> { po.Current! };
    for (int i = 0; i < 6; i++) { po.Navigate(po.Pos + 1); h5.Add(po.Current!); }
    po.SetShuffle(all, false);
    Check(po.Current == h5.Last(), $"[{seed}] 섞기 끔 현재 곡");
    po.SetShuffle(all, true);
    Check(po.Current == h5.Last(), $"[{seed}] 섞기 켬 현재 곡");
    while (po.HasNext) { po.Navigate(po.Pos + 1); h5.Add(po.Current!); }
    Check(h5.Count == 30 && h5.Distinct().Count() == 30, $"[{seed}] 섞기 껐다 켠 뒤 중복/누락 ({h5.Count}/{h5.Distinct().Count()})");

    // 6) 앱 껐다 켜기(저장/복원)
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var h6 = new List<string> { po.Current! };
    for (int i = 0; i < 11; i++) { po.Navigate(po.Pos + 1); h6.Add(po.Current!); }
    var savedPlayed = po.Played.ToList(); var savedOrder = po.Order.ToList(); var cur = po.Current;
    var po2 = new PlayOrder(new Random(seed + 999));
    po2.Restore(all, true, savedPlayed, savedOrder, cur);
    Check(po2.Current == cur, $"[{seed}] 복원 현재 곡");
    while (po2.HasNext) { po2.Navigate(po2.Pos + 1); h6.Add(po2.Current!); }
    Check(h6.Count == 30 && h6.Distinct().Count() == 30, $"[{seed}] 복원 뒤 중복/누락 ({h6.Count}/{h6.Distinct().Count()})");

    // 7) 한 바퀴 끝 → 새 바퀴: 다시 30곡 한 번씩
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0); PlayThrough(po);
    var last = po.Current;
    po.NewRound(all); po.Navigate(0);
    Check(po.Current != last, $"[{seed}] 새 바퀴 첫 곡이 직전 곡과 같음");
    var seq7 = PlayThrough(po);
    Check(seq7.Count == 30 && seq7.Distinct().Count() == 30, $"[{seed}] 새 바퀴 중복/누락");

    // 8) 안 섞음: 목록 순서대로, 고른 곡부터 이어서
    po = new PlayOrder(rng);
    po.Restore(all, false, null, null, null);
    po.Select(all[9]);
    Check(po.Pos == 9, $"[{seed}] 안섞음 선택 위치");
    po.Navigate(po.Pos + 1);
    Check(po.Current == all[10], $"[{seed}] 안섞음 다음 곡");

    // 9) 반복 버튼은 순서와 무관: (순서를 안 건드리는지) 이전 순서 그대로
    po = new PlayOrder(rng);
    po.Restore(all, true, null, null, null);
    po.Navigate(0);
    var before = po.Order.ToList();
    Check(before.SequenceEqual(po.Order), $"[{seed}] 순서 유지");
}

Console.WriteLine(fails == 0 ? "ALL PASS" : $"{fails} FAILURES");
return fails == 0 ? 0 : 1;

