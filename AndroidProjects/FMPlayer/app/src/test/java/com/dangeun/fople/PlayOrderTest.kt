package com.dangeun.fople

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Windows FopleOrderTest와 동일한 200시드 셔플·순서 무결성 검증 테스트. */
class PlayOrderTest {

    private fun songs(n: Int, pre: String = "s"): List<String> =
        (1..n).map { "content://doc/$pre$it.mp3" }

    private fun playThrough(po: PlayOrder, maxSteps: Int = 1000): List<String> {
        val seq = ArrayList<String>()
        po.current?.let { seq.add(it) }
        var step = 0
        while (step < maxSteps && po.hasNext) {
            po.navigate(po.pos + 1)
            seq.add(po.current!!)
            step++
        }
        return seq
    }

    @Test
    fun allScenariosAcross200Seeds() {
        for (seed in 0 until 200) {
            val rng = Random(seed)
            val all = songs(50)

            // 1) 기본: 섞기로 한 바퀴 — 모든 곡이 정확히 한 번
            var po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val seq = playThrough(po)
            assertEquals("[$seed] 한 바퀴 개수", 50, seq.size)
            assertEquals("[$seed] 한 바퀴 중복 없음", 50, seq.distinct().size)

            // 2) 중간에 목록에서 곡 선택: 들은 곡이 다시 나오지 않아야 한다
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val heard = mutableListOf(po.current!!)
            repeat(9) { po.navigate(po.pos + 1); heard.add(po.current!!) }
            val unheard = all.filter { it !in heard }
            val pick = unheard[rng.nextInt(unheard.size)]
            po.select(pick)
            heard.add(pick)
            while (po.hasNext) { po.navigate(po.pos + 1); heard.add(po.current!!) }
            assertEquals("[$seed] 곡 선택 뒤 개수", 50, heard.size)
            assertEquals("[$seed] 곡 선택 뒤 중복 없음", 50, heard.distinct().size)

            // 3) 폴더 추가/삭제: 현재 곡 유지, 추가곡 전원 재생, 삭제곡 미출현, 중복 없음
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val h3 = mutableListOf(po.current!!)
            repeat(14) { po.navigate(po.pos + 1); h3.add(po.current!!) }
            val added = songs(5, "new")
            val removed = all.filter { it !in h3 }.take(5)
            val all2 = all.filter { it !in removed } + added
            po.updateLibrary(all2)
            assertEquals("[$seed] 폴더 변경 뒤 현재 곡 유지", h3.last(), po.current)
            while (po.hasNext) { po.navigate(po.pos + 1); h3.add(po.current!!) }
            assertEquals("[$seed] 폴더 변경 뒤 중복 없음", h3.size, h3.distinct().size)
            assertTrue("[$seed] 추가곡 포함 누락 없음", all2.all { it in h3 })
            assertTrue("[$seed] 삭제곡 미출현", removed.none { it in h3 })

            // 4) 이전 곡 → 다음 곡: 같은 곡으로 돌아가고 중복 없음
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val h4 = mutableListOf(po.current!!)
            repeat(5) { po.navigate(po.pos + 1); h4.add(po.current!!) }
            po.navigate(po.pos - 1); po.navigate(po.pos - 1)
            assertEquals("[$seed] 이전 곡 2번", h4[3], po.current)
            po.navigate(po.pos + 1); po.navigate(po.pos + 1)
            assertEquals("[$seed] 다음 곡 2번 복귀", h4[5], po.current)
            val rest4 = ArrayList<String>()
            while (po.hasNext) { po.navigate(po.pos + 1); rest4.add(po.current!!) }
            assertEquals("[$seed] 이전/다음 뒤 한 바퀴", 50, (h4 + rest4).distinct().size)
            assertEquals("[$seed] 이전/다음 뒤 총 길이", 50, h4.size + rest4.size)

            // 5) 섞기 끄고 켜기: 들은 곡은 다시 나오지 않아야 한다
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val h5 = mutableListOf(po.current!!)
            repeat(6) { po.navigate(po.pos + 1); h5.add(po.current!!) }
            po.setShuffle(all, false)
            assertEquals("[$seed] 섞기 끔 현재 곡", h5.last(), po.current)
            po.setShuffle(all, true)
            assertEquals("[$seed] 섞기 켬 현재 곡", h5.last(), po.current)
            while (po.hasNext) { po.navigate(po.pos + 1); h5.add(po.current!!) }
            assertEquals("[$seed] 섞기 토글 뒤 개수", 50, h5.size)
            assertEquals("[$seed] 섞기 토글 뒤 중복 없음", 50, h5.distinct().size)

            // 6) 앱 껐다 켜기(저장/복원)
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            val h6 = mutableListOf(po.current!!)
            repeat(19) { po.navigate(po.pos + 1); h6.add(po.current!!) }
            val savedPlayed = po.played.toList()
            val savedOrder = po.order.toList()
            val cur = po.current
            val po2 = PlayOrder(Random(seed + 999))
            po2.restore(all, true, savedPlayed, savedOrder, cur)
            assertEquals("[$seed] 복원 현재 곡", cur, po2.current)
            while (po2.hasNext) { po2.navigate(po2.pos + 1); h6.add(po2.current!!) }
            assertEquals("[$seed] 복원 뒤 개수", 50, h6.size)
            assertEquals("[$seed] 복원 뒤 중복 없음", 50, h6.distinct().size)

            // 7) 한 바퀴 끝 → 새 바퀴 (직전 곡 회피 포함)
            po = PlayOrder(rng)
            po.restore(all, true, null, null, null)
            po.navigate(0)
            playThrough(po)
            val last = po.current!!
            val firstOfOld = po.order[0]
            po.newRoundStartingAt(all, firstOfOld, avoidNext = last)
            assertNotEquals("[$seed] 새 바퀴 첫 곡 != 직전 곡", last, po.current)
            val seq7 = playThrough(po)
            assertEquals("[$seed] 새 바퀴 개수", 50, seq7.size)
            assertEquals("[$seed] 새 바퀴 중복 없음", 50, seq7.distinct().size)
            assertNotEquals("[$seed] 새 바퀴 2번째 곡 != 직전 곡", last, seq7[1])

            // 8) 안 섞음: 목록 순서대로
            po = PlayOrder(rng)
            po.restore(all, false, null, null, null)
            po.select(all[9])
            assertEquals("[$seed] 안섞음 위치", 9, po.pos)
            po.navigate(po.pos + 1)
            assertEquals("[$seed] 안섞음 다음 곡", all[10], po.current)
        }
    }
}
