package top.maplex.incisionthird

import taboolib.common.platform.Plugin
import taboolib.module.incision.annotation.Lead
import taboolib.module.incision.annotation.Pointcut
import taboolib.module.incision.annotation.Selector
import taboolib.module.incision.annotation.SelectorKind
import taboolib.module.incision.annotation.Surgeon
import taboolib.module.incision.api.Theatre

object ThirdPlugin : Plugin() {
    override fun onActive() {
        System.setProperty("incision.bridge.third.hits", "0")
        System.setProperty("incision.bridge.third.enabled", "true")
    }

    override fun onDisable() {
        System.setProperty("incision.bridge.third.enabled", "false")
    }
}

@Surgeon
object ThirdSurgeon {
    @Lead(pointcut = Pointcut(anyOf = [Selector(
        kind = SelectorKind.METHOD, owner = "org/bukkit/Bukkit", name = "getMaxPlayers", descriptor = "()I"
    )]))
    fun onGetMaxPlayers(theatre: Theatre) {
        val key = "incision.bridge.third.hits"
        System.setProperty(key, (System.getProperty(key, "0").toInt() + 1).toString())
        if (System.getProperty("incision.bridge.sequence.active").toBoolean()) {
            val sequence = System.getProperty("incision.bridge.sequence", "")
            System.setProperty("incision.bridge.sequence", listOf(sequence, "third").filter { it.isNotEmpty() }.joinToString(","))
        }
    }
}
