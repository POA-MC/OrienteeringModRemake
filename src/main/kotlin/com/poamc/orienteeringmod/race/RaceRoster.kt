package com.poamc.orienteeringmod.race

import kotlinx.serialization.Serializable

@Serializable
internal data class RosterFile(val groups: List<RosterGroup>)

@Serializable
internal data class RosterGroup(val name: String, val courses: List<String>, val players: List<String>? = null)

internal data class RosterMember(val name: String, val course: String)
internal data class RaceGroup(val name: String, val members: List<RosterMember>)

internal class RaceRoster(match: RaceMatch, val definitions: List<RosterGroup>) {
    val groups: List<RaceGroup>
    private val groupsByPlayer = mutableMapOf<String, RaceGroup>()
    private val coursesByPlayer = mutableMapOf<String, String>()

    init {
        require(match.type == MatchType.SINGLE || definitions.isNotEmpty()) { "队伍名册为空" }
        require(definitions.distinctBy { it.name }.size == definitions.size) { "名册中有重复的组名" }
        groups = definitions.map { spec ->
            val group = resolveGroup(match, spec)
            for ((name, course) in group.members) {
                requireFileName(name)
                require(match.type == MatchType.SINGLE || name !in match.spectators) { "旁观者 $name 不能占用队伍名额" }
                require(groupsByPlayer.put(name, group) == null) { "名册重复登记了 $name" }
                coursesByPlayer[name] = course
            }
            group
        }
    }

    private fun resolveGroup(match: RaceMatch, spec: RosterGroup): RaceGroup {
        val name = requireFileName(spec.name)
        val courses = spec.courses.map(match::course)
        val members = when (match.type) {
            MatchType.SINGLE -> {
                require(courses.size == 1) { "个人赛选手 $name 应分配一条路线" }
                listOf(RosterMember(name, courses.single().name))
            }

            MatchType.RELAY -> {
                require(courses.size >= 2) { "接力队 $name 至少需要两棒" }
                val names = spec.players ?: courses.indices.map { "$name-${it + 1}" }
                require(names.size == courses.size) { "接力队 $name 的选手数与棒数不同" }
                names.zip(courses) { player, course -> RosterMember(player, course.name) }
            }

            MatchType.TEAM -> {
                require(courses.singleOrNull()?.type == CourseType.TEAM) { "团队 $name 需要共用一条 team 路线" }
                val names = spec.players
                require(!names.isNullOrEmpty()) { "团队 $name 需要在 players 中列出队员" }
                names.map { RosterMember(it, courses.single().name) }
            }
        }
        return RaceGroup(name, members)
    }

    fun groupOf(player: String): RaceGroup? = groupsByPlayer[player]
    fun courseOf(player: String): String? = coursesByPlayer[player]
}
