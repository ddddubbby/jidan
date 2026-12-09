package com.jidan.receiving.data

import com.jidan.receiving.core.Session
import java.io.File

/**
 * 本地草稿（开发规格 9.4）：Session 每次变化写入 JSON；进程回收后恢复。
 * 不是离线功能——提交成功或放弃整单后删除。
 * 一个账号一份（[of]），同一个文件就是同一份草稿。
 */
data class SessionStore(private val file: File) {
    fun save(session: Session) {
        file.writeText(session.toJson())
    }

    fun load(): Session? {
        if (!file.exists()) return null
        return try {
            Session.fromJson(file.readText())
        } catch (_: Throwable) {
            file.delete()
            null
        }
    }

    fun clear() {
        file.delete()
    }

    fun exists(): Boolean = file.exists()

    companion object {
        /** 旧版本不分账号的草稿。 */
        private const val LEGACY_FILE = "receiving_draft.json"

        /**
         * 账号 [phone] 在本机的草稿：换别的账号登录看不到，原账号再登录接着用（多租户方案 8.2）。
         * 旧版本留下的草稿归第一个用到草稿的账号，也就是升级时还登录着的磅秤员（一打开 APP 就归他）。
         */
        fun of(dir: File, phone: String): SessionStore {
            val own = File(dir, "receiving_draft_$phone.json")
            val legacy = File(dir, LEGACY_FILE)
            if (!own.exists() && legacy.exists()) legacy.renameTo(own)
            return SessionStore(own)
        }
    }
}
