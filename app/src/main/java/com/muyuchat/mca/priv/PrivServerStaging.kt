package com.muyuchat.mca.priv

import java.io.File

/**
 * 把内置特权通道的服务端「落到磁盘」：jar + token + 启动脚本。
 *
 * 为什么这些是纯函数而不是直接吃 `Context`：落盘结果（路径、权限、脚本内容）是这条通道
 * 最容易出错的一环，而它完全可以用临时目录在 JVM 上验证。`Context` 只在最外层出现。
 */
internal object PrivServerStaging {

    const val DIR_NAME = "priv"
    const val JAR_NAME = "mca-priv.jar"
    const val TOKEN_NAME = "token"
    const val PROOF_NAME = "proof"
    const val SCRIPT_NAME = "start.sh"

    data class Layout(
        val dir: File,
        val jar: File,
        val token: File,
        val proof: File,
        val script: File
    )

    fun layout(baseDir: File): Layout {
        val dir = File(baseDir, DIR_NAME)
        return Layout(
            dir = dir,
            jar = File(dir, JAR_NAME),
            token = File(dir, TOKEN_NAME),
            proof = File(dir, PROOF_NAME),
            script = File(dir, SCRIPT_NAME)
        )
    }

    /**
     * 写入 jar / token / 启动脚本。
     *
     * token 只在文件不存在时生成，避免每次调用都换掉正在运行的服务端的凭据。
     */
    fun stage(
        baseDir: File,
        jarBytes: ByteArray,
        existingToken: String? = null
    ): Layout {
        val layout = layout(baseDir)
        layout.dir.mkdirs()

        val jarCurrent = if (layout.jar.isFile) layout.jar.readBytes() else null
        if (jarCurrent == null || !jarCurrent.contentEquals(jarBytes)) {
            layout.jar.writeBytes(jarBytes)
        }

        val token = existingToken?.takeIf { it.length == 32 && it.all { c -> c in "0123456789abcdef" } }
            ?: if (layout.token.isFile) {
                layout.token.readText().trim().takeIf { it.length == 32 }
            } else {
                null
            }
            ?: PrivProtocol.newToken()
        layout.token.writeText(token)

        // 服务端证明：服务端必须读出同一个值并回传，客户端据此确认「对面是自己人」。
        val proof = if (layout.proof.isFile) {
            layout.proof.readText().trim().takeIf { it.length == 32 } ?: PrivProtocol.newToken()
        } else {
            PrivProtocol.newToken()
        }
        layout.proof.writeText(proof)

        layout.script.writeText(
            PrivProtocol.startScript(
                jarPath = layout.jar.absolutePath,
                tokenPath = layout.token.absolutePath,
                proofPath = layout.proof.absolutePath
            )
        )
        layout.script.setExecutable(true, false)
        return layout
    }

    /** 服务端文件是否已经落到可被 shell 读取的位置。 */
    fun isStaged(layout: Layout): Boolean =
        layout.jar.isFile && layout.jar.length() > 0L &&
            layout.token.isFile && layout.token.length() > 0L &&
            layout.proof.isFile && layout.proof.length() > 0L
}