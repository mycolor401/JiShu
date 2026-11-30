package dev.jishu.agent.core

import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/**
 * 进程内统一的 HTTP 客户端。
 *
 * 原先 OpenAiClient / McpClient / BalanceClient / WebFetchTool / RootfsDownloader
 * 各自 new 一个 OkHttpClient，等于五套连接池 + 五套调度线程池：
 * - 每条连接都要重新 TLS 握手，切会话、查余额、抓网页互不复用；
 * - 每个 client 常驻若干空闲线程，App 整体线程数虚高；
 * - 超时策略散落在五处，改一个口径要翻五个文件。
 *
 * 这里用 [base] 持有唯一的 ConnectionPool + Dispatcher，其余客户端经
 * [OkHttpClient.newBuilder] 派生——派生出的 client 共享连接池与线程池，
 * 只覆盖超时/重定向这类自身关心的策略。
 */
object Http {

    /** 空闲连接保留 8 条 5 分钟，够覆盖「连续对话 + 并发工具调用」的常见形态。 */
    private val pool = ConnectionPool(8, 5, TimeUnit.MINUTES)

    /**
     * 共享调度器。
     *
     * OkHttp 默认 maxRequestsPerHost=5，五个 client 各一份时相当于 25 条并发；
     * 合成一份后要显式放大，否则同时开会话、抓网页、下载会被同一个上限卡住。
     */
    private val dispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    private val base: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(pool)
        .dispatcher(dispatcher)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * 派生客户端：只覆盖超时与重定向，连接池/线程池沿用 [base]。
     *
     * @param callSeconds 整次调用的总超时，0 表示不限（大文件下载必须不限）
     */
    fun derived(
        connectSeconds: Long = 30,
        readSeconds: Long = 60,
        writeSeconds: Long = 60,
        callSeconds: Long = 0,
        followRedirects: Boolean = true,
    ): OkHttpClient = base.newBuilder()
        .connectTimeout(connectSeconds, TimeUnit.SECONDS)
        .readTimeout(readSeconds, TimeUnit.SECONDS)
        .writeTimeout(writeSeconds, TimeUnit.SECONDS)
        .callTimeout(callSeconds, TimeUnit.SECONDS)
        .followRedirects(followRedirects)
        .followSslRedirects(followRedirects)
        .build()

    /**
     * 模型流式对话。
     *
     * read 给足 300 秒：推理模型思考期间可能长时间不吐 chunk，90 秒会把正常的
     * 长时间思考误判断线（原 OpenAiClient 里踩过这个坑）。
     */
    val llm: OkHttpClient by lazy { derived(30, 300, 60) }

    /** 余额/额度这类短查询：快点失败比一直转圈有用。 */
    val shortCall: OkHttpClient by lazy { derived(10, 15, 15, callSeconds = 20) }

    /** MCP JSON-RPC：服务端可能跑工具，读超时给宽一点。 */
    val mcp: OkHttpClient by lazy { derived(20, 90, 30) }

    /** 网页抓取：跟随重定向。 */
    val web: OkHttpClient by lazy { derived(15, 30, 30, callSeconds = 45) }

    /** 大文件下载：callTimeout=0，否则几百 MB 的包会被整体超时打断。 */
    val download: OkHttpClient by lazy { derived(20, 60, 30, callSeconds = 0) }
}
