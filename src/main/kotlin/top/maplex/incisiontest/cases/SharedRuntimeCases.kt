package top.maplex.incisiontest.cases

import taboolib.module.incision.annotation.SurgeryDesk
import taboolib.module.incision.api.Incision
import taboolib.module.incision.dsl.Scalpel
import taboolib.module.incision.operation.*
import top.maplex.incisiontest.fixture.SharedRuntimeFixture
import top.maplex.incisiontest.runCase

@SurgeryDesk
object SharedRuntimeCases {
    private const val OWNER = "top.maplex.incisiontest.fixture.SharedRuntimeFixture"
    private const val SCALE = "$OWNER#scale(int)int"

    fun nullable() = runCase("shared-null-once") { a, _ ->
        val subject = SharedRuntimeFixture()
        var hits = 0
        Scalpel.scoped { splice("$OWNER#nullable()java.lang.String") { hits++; it.resume.proceed() } }.run {
            a.check(subject.nullable() == null, "业务 null 原样返回")
            a.equal(1, hits, "旧 Splice 命中一次")
            a.equal(1, subject.calls, "原方法不可二次执行")
        }
    }

    fun chain() = runCase("shared-operation-chain") { a, _ ->
        val subject = SharedRuntimeFixture()
        Scalpel.scoped {
            splice(SCALE) { (it.resume.proceed() as Int) + 1 }
            modifyArg<Int>(SCALE, 0) { it + 2 }
            modifyReturnValue<Int>(SCALE) { it * 2 }
        }.run {
            a.equal(31, subject.scale(3), "旧 Splice + 参数改写 + 返回值变换")
            a.equal(1, subject.calls, "原方法一次")
        }
        val seen = mutableListOf<Int?>()
        val count = Incision.attachment<SharedRuntimeFixture, Int> { 0 }
        try {
            Scalpel.scoped {
                shareInvocation()
                lead(SCALE) { ctx ->
                    val slot = Incision.share<Int>("argument")
                    seen.add(slot.value)
                    slot.value = ctx.arg(0)
                }
                trail(SCALE) { ctx ->
                    seen.add(Incision.share<Int>("argument").value)
                    val receiver = ctx.self as SharedRuntimeFixture
                    count[receiver] = count[receiver] + 1
                }
            }.run {
                a.equal(12, subject.scale(4), "共享上下文不改变原始结果")
                a.equal(15, subject.scale(5), "再次调用原始结果")
            }
            a.equal(listOf(null, 4, null, 5), seen, "同调用共享、不同调用清空")
            a.equal(2, count[subject], "附加字段跨调用保留")
            a.equal(0, count[SharedRuntimeFixture()], "附加字段按对象身份隔离")
        } finally { count.close() }
    }

    fun site() = runCase("shared-operation-site") { a, _ ->
        val subject = SharedRuntimeFixture()
        val host = "$OWNER#host(int)int"
        Scalpel.scoped {
            modifyExpressionValue<Int>(host, InvokeSite(SCALE)) { it + 10 }
            modifyArg<Int>(host, 0, InvokeSite(SCALE)) { it * 2 }
        }.run {
            a.equal(29, subject.host(3), "同位点组合")
            a.equal(1, subject.calls, "被包装调用一次")
        }
        a.equal(10, subject.host(3), "撤销位点恢复")
    }

    fun heal() = runCase("shared-operation-heal") { a, _ ->
        val subject = SharedRuntimeFixture()
        val first = Scalpel.transient { modifyReturnValue<Int>(SCALE) { it + 10 } }
        try {
            Scalpel.scoped { modifyReturnValue<Int>(SCALE) { it * 2 } }.run {
                a.equal(28, subject.scale(3), "共享入口按注册顺序嵌套")
            }
            a.equal(19, subject.scale(3), "保留首个处理器")
        } finally { first.heal() }
        a.equal(9, subject.scale(3), "最后一个处理器卸载")
        a.equal(3, subject.calls, "每次调用恰好一次")
    }
}
