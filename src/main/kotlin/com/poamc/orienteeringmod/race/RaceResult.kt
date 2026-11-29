package com.poamc.orienteeringmod.race

internal class RaceResult private constructor(
    private val match: RaceMatch, private val run: PlayerRun, private val course: RaceCourse, val grade: RaceGrade,
) {
    companion object {
        fun of(match: RaceMatch, run: PlayerRun): RaceResult? {
            val course = match.course(run.courseName)
            return run.grade(course, match.deathMinutes, match.backPenalty)?.let { RaceResult(match, run, course, it) }
        }
    }

    fun strip(): String = "${match.name}\n${personalDetails()}"

    fun personalDetails(): String = buildString {
        val status = when {
            run.aborted -> {
                "取消资格（DSQ）"
            }

            grade.qualified -> {
                "合格"
            }

            else -> {
                "不合格"
            }
        }
        appendLine("${run.playerName} · ${course.name} · ${formatRaceTime(grade.totalTenths)} · $status")
        if (run.deaths > 0 || run.backs.isNotEmpty()) {
            appendLine("原始用时 ${formatRaceTime(grade.rawTenths)} · 死亡 ${run.deaths} · 回溯 ${run.backs.size}")
        }
        grade.score?.let { appendLine("积分 $it") }
        for (split in grade.splits) {
            appendLine("${split.code ?: "EN"}\t${formatRaceTime(split.tenths)}\t${splitMark(split)}")
        }
        if (run.backs.isNotEmpty()) {
            appendLine("回溯明细（序号、比赛用时、目标和往返坐标见各行）")
            run.backRows(match.name).forEach { appendLine(it) }
        }
    }

    private fun splitMark(split: Split): String = when {
        split.correct -> {
            "✓"
        }

        course.type == CourseType.TEAM && split.code in course.sharedCheckpoints.orEmpty() -> {
            "分点"
        }

        else -> {
            "×"
        }
    }

    fun summaryRow(): String {
        val qualification = if (grade.qualified) {
            "T"
        } else {
            "F"
        }
        return listOfNotNull(
            match.name, course.type.column, course.name, run.playerName,
            formatRaceTime(grade.rawTenths), run.deaths, run.backs.size, formatRaceTime(grade.totalTenths),
            qualification, grade.score
        ).joinToString("\t")
    }

    fun splitRow(): String = buildString {
        append("${match.name}\t${course.name}\t${run.playerName}\t")
        for ((code, tenths) in grade.splits) {
            append("${code ?: "EN"}\t${formatRaceTime(tenths)}\t")
        }
    }

}

internal fun PlayerRun.backRows(matchName: String): List<String> = backs.mapIndexed { index, back ->
    val time = formatRaceTime((back.tick - startTick).coerceAtLeast(0) / 2)
    "${matchName}\t${playerName}\t${courseName}\t${index + 1}\t$time\t${back.label}\t${back.destination.columns()}\t${back.from.columns()}"
}
