package com.poamc.orienteeringmod.race

/** Formats a finished run for the result receipt and the `/ORT stat` files. */
internal class RaceResult private constructor(
    private val match: RaceMatch, private val run: PlayerRun, private val course: RaceCourse, val grade: RaceGrade,
) {
    companion object {
        /** Score [run] against its course, or return null when the runner has not finished. */
        fun of(match: RaceMatch, run: PlayerRun): RaceResult? {
            val course = match.course(run.courseName)
            return run.grade(course, match.deathMinutes, match.backPenalty)?.let { RaceResult(match, run, course, it) }
        }
    }

    /** Full receipt written to `<match>_<player>.txt`, or a chat-friendly version without tab characters. */
    fun strip(forChat: Boolean = false): String = "${match.name}\n${personalDetails(forChat)}"

    /** Status line, penalties, score and every split with its check mark. */
    fun personalDetails(forChat: Boolean = false): String = buildString {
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
        val splitSeparator = if (forChat) {
            " · "
        } else {
            "\t"
        }
        for (split in grade.splits) {
            appendLine("${split.code ?: "EN"}$splitSeparator${formatRaceTime(split.tenths)}$splitSeparator${splitMark(split)}")
        }
        if (run.backs.isNotEmpty()) {
            if (forChat) {
                appendLine("回溯明细")
                run.backChatRows().forEach { appendLine(it) }
            } else {
                appendLine("回溯明细（序号、比赛用时、目标和往返坐标见各行）")
                run.backRows(match.name).forEach { appendLine(it) }
            }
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

    /** One tab-separated row of `0_stat.txt`. */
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

    /** One tab-separated split row of `1_statdetail.txt`. */
    fun splitRow(): String = buildString {
        append("${match.name}\t${course.name}\t${run.playerName}\t")
        for ((code, tenths) in grade.splits) {
            append("${code ?: "EN"}\t${formatRaceTime(tenths)}\t")
        }
    }

}

internal fun PlayerRun.backRows(matchName: String): List<String> = backs.mapIndexed { index, back ->
    "${matchName}\t${playerName}\t${courseName}\t${index + 1}\t${backTime(back)}\t${back.label}\t${back.destination.columns()}\t${back.from.columns()}"
}

private fun PlayerRun.backChatRows(): List<String> = backs.mapIndexed { index, back ->
    "#${index + 1} · ${backTime(back)} · 回到 ${back.label} (${back.destination.coordinates()}) · 原位 (${back.from.coordinates()})"
}

private fun PlayerRun.backTime(back: BackRecord): String = formatRaceTime((back.tick - startTick).coerceAtLeast(0) / 2)
