package com.poamc.orienteeringmod.race

/**
 * Scores a relay or team entry: relays sum finished legs, teams take the slowest member and
 * require every shared checkpoint to be covered.
 */
internal class GroupResult(
    private val match: RaceMatch, private val group: RaceGroup, lookup: (String) -> PlayerRun?,
) {
    private data class Member(val slot: RosterMember, val run: PlayerRun?, val result: RaceResult?)

    private val members = group.members.map { slot ->
        val run = lookup(slot.name)
        Member(slot, run, run?.let { RaceResult.of(match, it) })
    }
    private val relay = match.type == MatchType.RELAY
    private val grades = members.mapNotNull { it.result?.grade }
    private val qualifiedCount = grades.count { it.qualified }
    private val allEnded = grades.size == members.size
    private val published = if (relay) {
        grades.isNotEmpty()
    } else {
        allEnded
    }
    private val total = if (relay) {
        grades.sumOf { it.totalTenths }
    } else {
        grades.maxOfOrNull { it.totalTenths } ?: 0L
    }
    private val missing = if (relay || !allEnded) {
        emptyList()
    } else {
        val visited = mutableSetOf<Int>()
        members.forEach { member -> member.run?.punches?.mapTo(visited) { it.code } }
        match.course(group.members.first().course).sharedCheckpoints.orEmpty().filterNot(visited::contains)
    }
    private val teamQualified = allEnded && qualifiedCount == members.size && missing.isEmpty()

    /** Summary row for `0_stat.txt`; relays show qualified legs, teams show T/F. */
    fun summaryRow(): String? {
        if (!published) {
            return null
        }
        val outcome = when {
            relay -> {
                qualifiedCount.toString()
            }

            teamQualified -> {
                "T"
            }

            else -> {
                "F"
            }
        }
        return "${group.name}\t$outcome\t${formatRaceTime(total)}"
    }

    private fun status(): String {
        val progress = "${group.name} · ${match.type.displayName} · 已结束 ${grades.size}/${members.size}"
        if (relay) {
            val legs = "$progress · 合格棒数 $qualifiedCount"
            return if (published) {
                "$legs · 累计用时 ${formatRaceTime(total)}"
            } else {
                legs
            }
        }
        if (!published) {
            return "$progress · 等待全员结束"
        }
        val qualification = if (teamQualified) {
            "合格"
        } else {
            "不合格"
        }
        val coverage = if (missing.isEmpty()) {
            "分点齐全"
        } else {
            "缺少分点 ${missing.joinToString("、")}"
        }
        return "$progress · $qualification · 团队用时 ${formatRaceTime(total)} · $coverage"
    }

    /** A receipt contains every member. In chat each player sees just their own splits without tabs. */
    fun strip(forPlayer: String? = null, forChat: Boolean = forPlayer != null): String = buildString {
        appendLine(match.name)
        appendLine(status())
        for ((index, member) in members.withIndex()) {
            if (forPlayer != null && member.slot.name != forPlayer) {
                continue
            }
            if (relay) {
                append("第 ${index + 1} 棒 · ")
            }
            appendMember(member, forChat)
        }
    }

    private fun StringBuilder.appendMember(member: Member, forChat: Boolean) {
        if (published && member.result != null) {
            append(member.result.personalDetails(forChat))
            return
        }
        val state = when {
            member.result != null -> {
                "已结束"
            }

            member.run != null -> {
                "进行中"
            }

            else -> {
                "未出发"
            }
        }
        appendLine("${member.slot.name} · ${member.slot.course} · $state")
    }
}
