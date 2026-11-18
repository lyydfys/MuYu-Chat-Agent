package com.muyuchat.mca.priv

/**
 * M3 引导文案里那条**命令**的生成规则（纯函数）。
 *
 * 用户的处境是：App 里看到「还差一步」，但不知道该敲什么。这里把「敲什么」变成可测的字符串，
 * 而不是散落在 Composable 里的模板拼接 —— 文案改一次就能在单测里看到结果。
 */
internal object PrivChannelGuideText {

    /** 外部私有目录在设备上的挂载前缀（App 与 shell 都可读写）。 */
    const val EXTERNAL_FILES_PREFIX = "/sdcard/Android/data"

    /** 规范路径：`/sdcard/Android/data/<pkg>/files/priv/start.sh`。 */
    fun canonicalScriptPath(packageName: String): String =
        "$EXTERNAL_FILES_PREFIX/$packageName/files/${PrivServerStaging.DIR_NAME}/${PrivServerStaging.SCRIPT_NAME}"

    /**
     * 用户要粘进电脑终端的那条命令。
     *
     * 为什么要带 `adb shell`：服务端必须以 **shell 身份**启动，而 App 自己没有这个能力；
     * 这条命令是「一次 adb」的全部内容。
     */
    fun adbCommand(scriptPath: String): String = "adb shell sh $scriptPath"

    /** 用包名直接得到命令（脚本还没落盘时也能先展示）。 */
    fun adbCommandForPackage(packageName: String): String =
        adbCommand(canonicalScriptPath(packageName))

    /**
     * 选一条**真的存在**的命令给用户。
     *
     * 规范路径是按包名推出来的，但真实落盘位置可能不同（例如拿不到外部目录时会退回内部目录）。
     * 那种情况下把规范路径印出来等于让用户执行一个不存在的文件，所以只有当实际路径是
     * shell 可达的外部目录时才用它，否则退回规范路径（至少不会误导成「点一下就好」）。
     */
    fun commandFor(scriptPath: String?, packageName: String): String =
        if (scriptPath != null && isUserRunnable(scriptPath)) adbCommand(scriptPath)
        else adbCommandForPackage(packageName)

    /** 命令是否已经「可展示」：路径必须落在外部私有目录里，避免把内部路径给用户。 */
    fun isUserRunnable(scriptPath: String): Boolean =
        scriptPath.startsWith("$EXTERNAL_FILES_PREFIX/") && scriptPath.endsWith(".sh")
}