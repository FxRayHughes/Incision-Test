package top.maplex.incisiontest.cases

import taboolib.module.incision.annotation.Pointcut
import taboolib.module.incision.annotation.Selector
import taboolib.module.incision.annotation.SelectorKind
import taboolib.module.incision.annotation.Splice
import taboolib.module.incision.annotation.Surgeon
import taboolib.module.incision.annotation.SurgeryDesk
import taboolib.module.incision.api.Suture
import taboolib.module.incision.api.Theatre
import taboolib.module.incision.dsl.Scalpel
import top.maplex.incisiontest.Asserts
import top.maplex.incisiontest.CaseResult
import top.maplex.incisiontest.fixture.OverloadFixture
import top.maplex.incisiontest.fixture.OverloadSurgeonFixture
import top.maplex.incisiontest.runCase
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val FX = "top.maplex.incisiontest.fixture.OverloadFixture"
private const val M0 = "$FX#measure()int"
private const val M_S = "$FX#measure(java.lang.String)int"
private const val M_SI = "$FX#measure(java.lang.String,int)int"
private const val M_I = "$FX#measure(int)int"
private const val M_VA = "$FX#measure(java.lang.String[])int"
private const val M_J = "$FX#measure(long)java.lang.String"
private const val M_Z = "$FX#measure(boolean)int"
private const val M_ALL = "$FX#measure(*)"
private const val M_ALL_INT = "$FX#measure(*)int"
private const val ST_I = "$FX#measureStatic(int)int"
private const val ST_II = "$FX#measureStatic(int,int)int"
private const val ST_J = "$FX#measureStatic(long)long"

/** 原方法期望值（base=100），与 [OverloadFixture] 的公式一一对应。 */
private object Expect {
    const val M0 = 100
    fun s(s: String) = 100 + s.length
    fun si(s: String, k: Int) = (100 + s.length) * k
    fun i(n: Int) = 100 + n * 2
    fun va(vararg p: String) = 100 + p.sumOf { it.length }
    fun j(id: Long) = "id-${id + 100}"
}

/**
 * TabooLib#740 回归矩阵：同名重载各自生成伴生方法体，`resume.proceed()` 必须调用到对应重载的原逻辑。
 *
 * 修复前所有 `measure` 重载共用 `measure$body`，伴生类出现重复方法 → ClassFormatError → 伴生类整体缺失，
 * proceed 静默返回 null。因此这里每条断言都比对 proceed 的**具体数值**，并核对原方法计数器，
 * 区分「proceed 返回 null」「proceed 落到别的重载」「proceed 根本没执行原方法」三种失败形态。
 */
@SurgeryDesk
object OverloadBodyCases {

    /** 全部 int 返回值重载同时 splice + proceed，advice 在原结果上叠加各自偏移。 */
    fun testSpliceProceedAll(): CaseResult = runCase("overload-740-splice-proceed-all") { a, _ ->
        val fx = OverloadFixture()
        val s = Scalpel.transient {
            splice(M0) { th -> (th.resume.proceed() as Int) + 1 }
            splice(M_S) { th -> (th.resume.proceed() as Int) + 10 }
            splice(M_SI) { th -> (th.resume.proceed() as Int) + 100 }
            splice(M_I) { th -> (th.resume.proceed() as Int) + 1000 }
            splice(M_VA) { th -> (th.resume.proceed() as Int) + 10000 }
        }
        try {
            a.equal(Expect.M0 + 1, fx.measure(), "measure() proceed")
            a.equal(Expect.s("abc") + 10, fx.measure("abc"), "measure(String) proceed")
            a.equal(Expect.si("abc", 3) + 100, fx.measure("abc", 3), "measure(String,int) proceed")
            a.equal(Expect.i(7) + 1000, fx.measure(7), "measure(int) proceed")
            a.equal(Expect.va("a", "bb", "ccc") + 10000, fx.measure("a", "bb", "ccc"), "measure(String...) proceed")
            a.equal(5, fx.calls(), "5 个重载的原方法体各执行一次")
        } finally { s.heal() }
        a.equal(Expect.s("abc"), fx.measure("abc"), "heal 后 measure(String) 回到原逻辑")
    }

    /** proceed(vararg) 改写参数后放行，必须仍落到同一重载（参数个数/类型由调用方保证）。 */
    fun testProceedRewriteArgs(): CaseResult = runCase("overload-740-proceed-rewrite-args") { a, _ ->
        val fx = OverloadFixture()
        val s = Scalpel.transient {
            splice(M_SI) { th -> th.resume.proceed("abcdef", (th.args[1] as Int) + 1) }
            splice(M_S) { th -> th.resume.proceed("${th.args[0]}!") }
            splice(M_VA) { th -> th.resume.proceed(arrayOf("xyz", "w")) }
        }
        try {
            a.equal(Expect.si("abcdef", 3), fx.measure("ab", 2), "measure(String,int) 改参 proceed")
            a.equal(Expect.s("ab!"), fx.measure("ab"), "measure(String) 改参 proceed")
            // 单个 String 实参会被 Kotlin 解析到 measure(String)，必须用展开运算符强制选择 vararg 重载。
            a.equal(Expect.va("xyz", "w"), fx.measure(*arrayOf("q")), "measure(String...) 改参 proceed")
            a.equal(3, fx.calls(), "改参后原方法体各执行一次")
        } finally { s.heal() }
    }

    /** 非 int 返回值与异常出口：proceed 的返回值装箱/引用类型、异常透传都必须按重载正确处理。 */
    fun testReturnTypesAndThrow(): CaseResult = runCase("overload-740-return-and-throw") { a, _ ->
        val fx = OverloadFixture()
        var seen: Throwable? = null
        val s = Scalpel.transient {
            splice(M_J) { th -> "<" + th.resume.proceed() + ">" }
            splice(M_Z) { th ->
                try {
                    th.resume.proceed()
                } catch (t: Throwable) {
                    seen = t
                    throw t
                }
            }
        }
        try {
            a.equal("<${Expect.j(5)}>", fx.measure(5L), "measure(long)String proceed")
            a.equal(-100, fx.measure(false), "measure(boolean) 正常出口 proceed")
            val thrown = runCatching { fx.measure(true) }.exceptionOrNull()
            a.equal(IllegalStateException::class.java, thrown?.javaClass, "调用方收到原始异常类型")
            a.equal("boom-100", thrown?.message, "调用方收到原始异常消息")
            a.equal("boom-100", rootCause(seen)?.message, "advice 内 proceed 观察到原方法异常")
        } finally { s.heal() }
    }

    /** 静态重载：伴生方法体对静态目标同样需要按描述符区分。 */
    fun testStaticOverloads(): CaseResult = runCase("overload-740-static") { a, _ ->
        val s = Scalpel.transient {
            splice(ST_I) { th -> (th.resume.proceed() as Int) * 10 }
            splice(ST_II) { th -> (th.resume.proceed() as Int) * 100 }
            splice(ST_J) { th -> (th.resume.proceed() as Long) + 1 }
        }
        try {
            a.equal((4 + 1) * 10, OverloadFixture.measureStatic(4), "measureStatic(int)")
            a.equal(3 * 5 * 100, OverloadFixture.measureStatic(3, 5), "measureStatic(int,int)")
            a.equal(7L * 3 + 1, OverloadFixture.measureStatic(7L), "measureStatic(long)")
        } finally { s.heal() }
    }

    /**
     * 分批安装：两条 suture 先后作用于同一 owner 的不同重载，第二次织入会重新生成伴生类；
     * 先 heal 第一条后，第二条仍须完整可用，第一条的重载必须回到原逻辑。
     */
    fun testStaggeredInstallAndPartialHeal(): CaseResult = runCase("overload-740-staggered-heal") { a, _ ->
        val fx = OverloadFixture()
        val first = Scalpel.transient { splice(M_S) { th -> (th.resume.proceed() as Int) + 1 } }
        var second: Suture? = null
        try {
            a.equal(Expect.s("ab") + 1, fx.measure("ab"), "首批 measure(String)")
            second = Scalpel.transient {
                splice(M_I) { th -> (th.resume.proceed() as Int) + 2 }
                splice(M_SI) { th -> (th.resume.proceed() as Int) + 3 }
            }
            a.equal(Expect.s("ab") + 1, fx.measure("ab"), "第二批安装后首批仍有效")
            a.equal(Expect.i(5) + 2, fx.measure(5), "第二批 measure(int)")
            a.equal(Expect.si("ab", 2) + 3, fx.measure("ab", 2), "第二批 measure(String,int)")

            first.heal()
            a.equal(Expect.s("ab"), fx.measure("ab"), "首批 heal 后 measure(String) 回到原逻辑")
            a.equal(Expect.i(5) + 2, fx.measure(5), "首批 heal 后第二批 measure(int) 仍 proceed 正确")
            a.equal(Expect.si("ab", 2) + 3, fx.measure("ab", 2), "首批 heal 后第二批 measure(String,int) 仍 proceed 正确")
        } finally {
            first.heal()
            second?.heal()
        }
        a.equal(Expect.i(5), fx.measure(5), "全部 heal 后 measure(int) 回到原逻辑")
        a.equal(8, fx.calls(), "原方法体执行次数与调用次数一致")
    }

    /** 多轮安装 / 全部卸载 / 重装：按内容寻址的伴生类在复用时不得返回过期绑定。 */
    fun testReinstallCycles(): CaseResult = runCase("overload-740-reinstall-cycles") { a, _ ->
        val fx = OverloadFixture()
        for (round in 1..4) {
            val s = Scalpel.transient {
                splice(M_S) { th -> (th.resume.proceed() as Int) + round }
                if (round % 2 == 0) splice(M_I) { th -> (th.resume.proceed() as Int) - round }
            }
            try {
                a.equal(Expect.s("abcd") + round, fx.measure("abcd"), "第 $round 轮 measure(String)")
                val expectInt = if (round % 2 == 0) Expect.i(3) - round else Expect.i(3)
                a.equal(expectInt, fx.measure(3), "第 $round 轮 measure(int)")
            } finally { s.heal() }
            a.equal(Expect.s("abcd"), fx.measure("abcd"), "第 $round 轮 heal 后回到原逻辑")
        }
    }

    /** 通配 `measure(*)`：一条声明展开到全部重载（含 String 返回值与异常重载），proceed 各自落到原重载。 */
    fun testWildcardAllOverloads(): CaseResult = runCase("overload-740-wildcard-all") { a, _ ->
        val fx = OverloadFixture()
        val hits = AtomicInteger()
        val seenDescriptors = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val s = Scalpel.transient {
            splice(M_ALL) { th ->
                hits.incrementAndGet()
                seenDescriptors += th.target.descriptor
                th.resume.proceed()
            }
        }
        try {
            a.equal(Expect.M0, fx.measure(), "通配 measure()")
            a.equal(Expect.s("ab"), fx.measure("ab"), "通配 measure(String)")
            a.equal(Expect.si("ab", 4), fx.measure("ab", 4), "通配 measure(String,int)")
            a.equal(Expect.i(9), fx.measure(9), "通配 measure(int)")
            a.equal(Expect.va("x", "yy"), fx.measure("x", "yy"), "通配 measure(String...)")
            a.equal(Expect.j(1), fx.measure(1L), "通配 measure(long)String")
            a.equal(-100, fx.measure(false), "通配 measure(boolean)")
            a.equal(7, hits.get(), "通配 advice 对 7 个重载各命中一次")
            a.equal(7, seenDescriptors.size, "Theatre.target 暴露具体重载描述符而非通配描述符")
            a.check(seenDescriptors.none { it.contains('*') }, "target 描述符不应含通配：$seenDescriptors")
            a.equal(7, fx.calls(), "原方法体各执行一次")
        } finally { s.heal() }
    }

    /** 返回段限定 `measure(*)int`：String 返回的重载不得被命中，int 重载全部命中。 */
    fun testWildcardReturnFilter(): CaseResult = runCase("overload-740-wildcard-return-filter") { a, _ ->
        val fx = OverloadFixture()
        val hits = AtomicInteger()
        val s = Scalpel.transient {
            splice(M_ALL_INT) { th -> hits.incrementAndGet(); (th.resume.proceed() as Int) + 1 }
        }
        try {
            a.equal(Expect.s("abc") + 1, fx.measure("abc"), "(*)int 命中 measure(String)int")
            a.equal(Expect.i(2) + 1, fx.measure(2), "(*)int 命中 measure(int)int")
            a.equal(Expect.j(2), fx.measure(2L), "(*)int 不得命中 measure(long)String")
            a.equal(2, hits.get(), "仅 int 返回值重载命中")
        } finally { s.heal() }
    }

    /** 通配与具体声明叠加在同一重载上：两条 advice 串成一条链，proceed 只执行一次原方法。 */
    fun testWildcardPlusConcrete(): CaseResult = runCase("overload-740-wildcard-plus-concrete") { a, _ ->
        val fx = OverloadFixture()
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val wild = Scalpel.transient {
            splice(M_ALL) { th -> order += "wild"; th.resume.proceed() }
        }
        val concrete = Scalpel.transient {
            splice(M_S) { th -> order += "concrete"; (th.resume.proceed() as Int) * 2 }
        }
        try {
            a.equal(Expect.s("abc") * 2, fx.measure("abc"), "通配 + 具体 叠加结果")
            a.equal(1, fx.calls(), "叠加链只执行一次原方法体")
            a.equal(setOf("wild", "concrete"), order.toSet(), "两条 advice 均执行")
            a.equal(2, order.size, "每条 advice 恰好一次")
            order.clear()
            a.equal(Expect.i(4), fx.measure(4), "未被具体声明覆盖的重载只经过通配 advice")
            a.equal(listOf("wild"), order.toList(), "measure(int) 仅通配命中")
            concrete.heal()
            order.clear()
            a.equal(Expect.s("abc"), fx.measure("abc"), "heal 具体声明后通配仍在且结果正确")
            a.equal(listOf("wild"), order.toList(), "heal 具体声明后只剩通配")
        } finally {
            concrete.heal()
            wild.heal()
        }
    }

    /** 并发调用：多线程同时走 proceed，伴生方法缓存与绑定版本不得竞争出 null 或串重载。 */
    fun testConcurrentProceed(): CaseResult = runCase("overload-740-concurrent") { a, _ ->
        val fx = OverloadFixture()
        val s = Scalpel.transient {
            splice(M_S) { th -> (th.resume.proceed() as Int) + 1 }
            splice(M_I) { th -> (th.resume.proceed() as Int) + 2 }
            splice(M_SI) { th -> (th.resume.proceed() as Int) + 3 }
        }
        val pool = Executors.newFixedThreadPool(8)
        val bad = AtomicInteger()
        val firstBad = java.util.concurrent.atomic.AtomicReference<String>()
        try {
            val threads = 8
            val loops = 500
            val start = CountDownLatch(1)
            val done = CountDownLatch(threads)
            repeat(threads) { t ->
                pool.execute {
                    try {
                        start.await()
                        repeat(loops) { i ->
                            val str = "t$t-$i"
                            val r1 = fx.measure(str)
                            val r2 = fx.measure(i)
                            val r3 = fx.measure(str, 2)
                            if (r1 != Expect.s(str) + 1 || r2 != Expect.i(i) + 2 || r3 != Expect.si(str, 2) + 3) {
                                bad.incrementAndGet()
                                firstBad.compareAndSet(null, "t=$t i=$i r1=$r1 r2=$r2 r3=$r3")
                            }
                        }
                    } catch (e: Throwable) {
                        bad.incrementAndGet()
                        firstBad.compareAndSet(null, e.toString())
                    } finally { done.countDown() }
                }
            }
            start.countDown()
            a.isTrue(done.await(30, TimeUnit.SECONDS), "并发调用在 30s 内完成")
            a.equal(0, bad.get(), "并发 proceed 结果全部正确 (首个异常: ${firstBad.get()})")
        } finally {
            pool.shutdownNow()
            s.heal()
        }
    }

    private fun rootCause(t: Throwable?): Throwable? {
        var cur = t ?: return null
        while (cur.cause != null && cur.cause !== cur) cur = cur.cause!!
        return cur
    }
}

/**
 * #740 原始形态：@Surgeon 在插件启动期对未加载类声明同名重载 @Splice，类首次加载时织入。
 */
@Surgeon
object OverloadSurgeonCases {

    @Volatile var oneArgHits = 0
    @Volatile var twoArgHits = 0
    @Volatile var noArgHits = 0

    @Splice(pointcut = Pointcut(anyOf = [Selector(kind = SelectorKind.METHOD, owner = "top/maplex/incisiontest/fixture/OverloadSurgeonFixture", name = "measure", descriptor = "(Ljava/lang/String;)I")]))
    fun onMeasureOne(theatre: Theatre): Any? {
        oneArgHits++
        return (theatre.resume.proceed() as Int) + 1000
    }

    @Splice(pointcut = Pointcut(anyOf = [Selector(kind = SelectorKind.METHOD, owner = "top/maplex/incisiontest/fixture/OverloadSurgeonFixture", name = "measure", descriptor = "(Ljava/lang/String;I)I")]))
    fun onMeasureTwo(theatre: Theatre): Any? {
        twoArgHits++
        return theatre.resume.proceed(theatre.args[0], (theatre.args[1] as Int) + 1)
    }

    @Splice(pointcut = Pointcut(anyOf = [Selector(kind = SelectorKind.METHOD, owner = "top/maplex/incisiontest/fixture/OverloadSurgeonFixture", name = "measure", descriptor = "()I")]))
    fun onMeasureNone(theatre: Theatre): Any? {
        noArgHits++
        return (theatre.resume.proceed() as Int) * 3
    }

    fun testSurgeonPendingLoad(): CaseResult = runCase("overload-740-surgeon-pending-load") { a: Asserts, _ ->
        oneArgHits = 0; twoArgHits = 0; noArgHits = 0
        val fx = OverloadSurgeonFixture()
        a.equal(7 + 3 + 1000, fx.measure("abc"), "@Splice measure(String) proceed")
        a.equal((7 + 3) * 5, fx.measure("abc", 4), "@Splice measure(String,int) proceed(改参)")
        a.equal(7 * 3, fx.measure(), "@Splice measure() proceed")
        a.equal(1, oneArgHits, "measure(String) advice 命中")
        a.equal(1, twoArgHits, "measure(String,int) advice 命中")
        a.equal(1, noArgHits, "measure() advice 命中")
    }
}

/**
 * Gate 迁移到 6.5 共享根（`ClassLoaderBridge.sharedMap("incision.gate")`）后的实机验证。
 * 键名全部运行期拼接，避免测试插件构建时的包重定位把 `taboolib` 字面量改写掉。
 */
object SharedGateCases {

    private val rootKey = listOf("tabo" + "olib", "shared", "v1").joinToString(".")
    private val namespace = "incision" + ".gate"
    private val legacyHolder = listOf("tabo" + "olib", "incision", "gate", "IncisionGate\$V2").joinToString(".")

    fun testSharedSlot(): CaseResult = runCase("gate-shared-slot") { a, _ ->
        val root = System.getProperties()[rootKey] as? Map<*, *>
        a.notNull(root, "6.5 共享根 $rootKey 存在")
        val slots = root?.get(namespace) as? Map<*, *>
        a.notNull(slots, "共享根下存在 $namespace 命名空间")
        val gate = slots?.get("v2")
        a.notNull(gate, "API v2 Gate 已发布到共享槽位")
        a.equal(1, slots?.size ?: 0, "同一 JVM 只发布一个 API 版本的 Gate（多个插件复用同一实例）")
        val legacy = runCatching { Class.forName(legacyHolder, false, ClassLoader.getSystemClassLoader()) }.getOrNull()
        a.isNull(legacy, "不再向系统 ClassLoader 注入 holder 类")
        if (gate != null) a.note("gate=${gate.javaClass.name} loader=${gate.javaClass.classLoader}")
    }
}
