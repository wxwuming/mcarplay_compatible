/** 生成有界、白名单化的主屏控制诊断；不保存借用标识、不改变资源仲裁或发送行为。 */
package com.mcarplay.app.airplay

import android.util.Log

/** 供事件接收入口和会话装配层复用的主屏命令摘要。 */
internal object ScreenCommandDiagnostics {
    /** 每个资源或应用状态列表最多展开的条数；超出部分只记数量，限制单条日志大小。 */
    private const val MAX_ENTRIES = 8

    /** 诊断输出失败时使用的固定 logcat 标签，不向同一文件日志递归报告。 */
    private const val LOG_TAG = "ScreenDiagnostics"

    /** 只允许记录这些资源字段；借用标识另外只记类型和长度。 */
    private val resourceFields =
        listOf(
            "resourceID",
            "transferType",
            "transferPriority",
            "takeConstraint",
            "borrowConstraint",
            "unborrowConstraint",
            "entity",
            "permanentEntity",
            "borrowID",
        )

    /** 只记录固定的应用状态字段，未知字段仅计数。 */
    private val appStateFields = listOf("appStateID", "entity", "state", "speechMode")

    /** 资源请求容器允许展开的固定字段名，不输出接收端自定义键名。 */
    private val containerFields = listOf("resources", "appStates", "reasonStr", "url")

    /**
     * 描述主屏命令的输入位置和字段类型，保留错型与非整数等解析线索。
     * @param command 已解析的命令；字符串、二进制及借用标识不输出原值。
     * @return 包含 params 与顶层附加字段的有界摘要。
     */
    fun describe(command: Map<*, *>): String {
        val params = if (command.containsKey("params")) describeContainer(command["params"]) else "absent"
        val root = command.filterKeys { it != "type" && it != "params" }
        return "params=$params root=${describeContainer(root)}"
    }

    /**
     * 读取本控制客户端的仲裁状态；各个值是观察快照，不作为新的控制条件。
     * @param modes 本连接的仲裁器，不读取全局当前视频发送端。
     * @return 当前/永久归属、待重建及借用/让屏令牌状态，不包含令牌或设备标识。
     */
    fun state(modes: ModeArbiter): String {
        val description: String
        val resources: List<Map<String, Any?>>
        val borrowed: Boolean
        val handoffPending: Boolean
        val rebuild: Boolean
        synchronized(modes) {
            description = modes.describe()
            resources = modes.resourcesPayload()
            borrowed = modes.screenBorrowTicket != null
            handoffPending = modes.screenHandoffTicket != null
            rebuild = modes.screenNeedsRebuild
        }
        return "$description resources=${PlistShape.describe(
            resources,
        )} borrowTicket=$borrowed needsRebuild=$rebuild handoffTicket=$handoffPending"
    }

    /**
     * 尽力输出观察日志，快照或日志失败不改变原命令的分发结果。
     * @param appendLog 现有本地日志出口。
     * @param line 仅在本次输出时读取并格式化的诊断内容。
     * @return 无；失败只向 logcat 记录异常类型，不记录异常消息。
     */
    fun record(
        appendLog: (String) -> Unit,
        line: () -> String,
    ) {
        try {
            appendLog(line())
        } catch (error: Exception) {
            Log.w(LOG_TAG, "Screen diagnostic omitted: ${error.javaClass.simpleName}")
        }
    }

    /**
     * 描述固定字段容器，未知键仅计数，错型容器不递归展开。
     * @param value params 或顶层附加字段。
     * @return 白名单字段与额外字段数量。
     */
    private fun describeContainer(value: Any?): String {
        if (value !is Map<*, *>) return opaque(value)
        val fields =
            containerFields.filter(value::containsKey).map { key ->
                val detail =
                    when (key) {
                        "resources" -> describeEntries(value[key], resourceFields)
                        "appStates" -> describeEntries(value[key], appStateFields)
                        else -> opaque(value[key])
                    }
                "$key=$detail"
            }
        return (fields + "extraFields=${value.size - fields.size}").joinToString(", ", "{", "}")
    }

    /**
     * 有界展开资源或应用状态列表，每条记录只读取白名单字段。
     * @param value 预期为列表的协议值。
     * @param allowedFields 允许输出数值或标量类型的固定键名。
     * @return 总数、最多八条摘要及未展开数量；错型值只输出类型。
     */
    private fun describeEntries(
        value: Any?,
        allowedFields: List<String>,
    ): String {
        if (value !is List<*>) return opaque(value)
        val entries =
            value.take(MAX_ENTRIES).joinToString(", ", "[", "]") { entry ->
                if (entry !is Map<*, *>) {
                    opaque(entry)
                } else {
                    val fields =
                        allowedFields.filter(entry::containsKey).map { key ->
                            val field = entry[key]
                            val detail =
                                if (key != "borrowID" && (field is Number || field is Boolean)) {
                                    PlistShape.describe(field)
                                } else {
                                    opaque(field)
                                }
                            "$key=$detail"
                        }
                    (fields + "extraFields=${entry.size - fields.size}").joinToString(", ", "{", "}")
                }
            }
        return "list(total=${value.size}, omitted=${(value.size - MAX_ENTRIES).coerceAtLeast(0)}, entries=$entries)"
    }

    /**
     * 对不应公开内容的字段只给类型或长度，不调用不可信对象的 toString。
     * @param value 借用标识、文本、二进制或错型字段。
     * @return 不含数值标识、字典键、列表内容或原始文本的摘要。
     */
    private fun opaque(value: Any?): String =
        when (value) {
            null, is String, is ByteArray -> PlistShape.describe(value)
            is Number -> "number"
            is Boolean -> "boolean"
            is Map<*, *> -> "dict(${value.size})"
            is List<*> -> "list(${value.size})"
            else -> "unsupported"
        }
}
