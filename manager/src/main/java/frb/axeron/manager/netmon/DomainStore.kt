package frb.axeron.manager.netmon

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 「网络活动」的域名记录库（SQLite）。
 *
 * 一条记录 = 某个 uid 查过某个域名：最近一次时间、次数、解析到的地址（逗号分隔），
 * 以及**采样到的收发字节数**（v2 新增）。
 *
 * 用 uid + name 做主键 upsert，所以同一个应用反复查同一个域名只占一行、次数累加。
 *
 * ## 字节数为什么是「累加」而不是「覆盖」
 *
 * [PacketTrace] 每次只采几秒钟，得到的是**这次窗口内**的增量。因此这里存的是
 * 历次采样累加的合计；页面会标注「采样累计」。拿不到包级采样的设备上，
 * 这两列一直是 0，页面显示「—」而不是 0，避免把「没采到」伪装成「没用流量」。
 *
 * 为什么自建 SQLiteOpenHelper 而不用 Room：本模块只有一个表、几条 SQL，
 * 引 Room 需要额外的 KSP 与 schema 目录，改动面反而更大。
 */
object DomainStore {

    /** 一条记录。 */
    data class Entry(
        val name: String,
        val lastTs: Long,
        val count: Int,
        val addresses: String,
        /** 采样累计的发出字节。 */
        val sent: Long = 0L,
        /** 采样累计的收到字节。 */
        val received: Long = 0L,
    )

    private const val DB_NAME = "axter_netmon.db"

    /** v2：加了 sent / received 两列。 */
    private const val DB_VERSION = 2
    private const val TABLE = "lookups"

    private var helper: SQLiteOpenHelper? = null

    /** 待落库的记录（key = uid + 域名）。DNS 查询很密，攒一批再写，避免频繁事务。 */
    private val pending = LinkedHashMap<String, Pending>()

    private data class Pending(
        val uid: Int,
        val name: String,
        var lastTs: Long,
        var count: Int,
        var addresses: String,
    )

    /** 待落库的字节增量（key = uid + 域名）。采样很密，攒着一起加。 */
    private val pendingBytes = LinkedHashMap<String, PendingBytes>()

    private data class PendingBytes(
        val uid: Int,
        val name: String,
        var sent: Long,
        var received: Long,
    )

    @Synchronized
    private fun db(context: Context): SQLiteDatabase {
        val existing = helper
        if (existing != null) return existing.writableDatabase
        val created = object : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE $TABLE (" +
                            "uid INTEGER NOT NULL, " +
                            "name TEXT NOT NULL, " +
                            "last_ts INTEGER NOT NULL, " +
                            "count INTEGER NOT NULL, " +
                            "addresses TEXT NOT NULL, " +
                            "sent INTEGER NOT NULL DEFAULT 0, " +
                            "received INTEGER NOT NULL DEFAULT 0, " +
                            "PRIMARY KEY (uid, name))"
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                // v1 → v2：补两列，老记录默认 0（表示「还没有采样数据」）。
                if (oldVersion < 2) {
                    runCatching {
                        db.execSQL("ALTER TABLE $TABLE ADD COLUMN sent INTEGER NOT NULL DEFAULT 0")
                    }
                    runCatching {
                        db.execSQL("ALTER TABLE $TABLE ADD COLUMN received INTEGER NOT NULL DEFAULT 0")
                    }
                }
            }
        }
        helper = created
        return created.writableDatabase
    }

    /** 记一次查询（只进内存缓冲，等 [flush]）。 */
    @Synchronized
    fun record(uid: Int, name: String, ts: Long, answers: List<String>) {
        // 反向解析（x.x.x.x.in-addr.arpa）不是「应用访问的站点」，过滤掉。
        if (uid < 0 || name.isEmpty() || name.endsWith(".arpa")) return
        val key = uidKey(uid, name)
        val existing = pending[key]
        val joined = answers.take(8).joinToString(",")
        if (existing == null) {
            pending[key] = Pending(uid, name, ts, 1, joined)
        } else {
            existing.lastTs = maxOf(existing.lastTs, ts)
            existing.count += 1
            if (joined.isNotEmpty()) existing.addresses = joined
        }
        // 缓冲上限：一次页面加载可能瞬间几百条，超过就顺手落一次库。
        if (pending.size >= 400) flush(context = null)
    }

    /**
     * 累加某个域名的收发字节（来自 [PacketTrace] 的包级采样）。
     *
     * 只累加、不覆盖：调用方传的是「本次采样窗口内的增量」。
     */
    @Synchronized
    fun addBytes(context: Context?, uid: Int, name: String, sent: Long, received: Long) {
        if (uid < 0 || name.isEmpty()) return
        if (sent <= 0L && received <= 0L) return
        val key = uidKey(uid, name)
        val existing = pendingBytes[key]
        if (existing == null) {
            pendingBytes[key] = PendingBytes(uid, name, sent, received)
        } else {
            existing.sent += sent
            existing.received += received
        }
        if (pendingBytes.size >= 400) flush(context = null)
    }

    private fun uidKey(uid: Int, name: String) = "$uid@$name"

    /** 把缓冲写入数据库。传入 null 时沿用上一次的 Context（服务里高频调用）。 */
    @Synchronized
    fun flush(context: Context?) {
        val batch = ArrayList(pending.values)
        val bytes = ArrayList(pendingBytes.values)
        pending.clear()
        pendingBytes.clear()
        if (batch.isEmpty() && bytes.isEmpty()) return
        val ctx = context ?: lastContext ?: return
        lastContext = ctx
        runCatching {
            val db = db(ctx)
            db.beginTransaction()
            try {
                for (item in batch) {
                    val updated = db.update(
                        TABLE,
                        ContentValues().apply {
                            put("last_ts", item.lastTs)
                            put("count", item.count)
                            put("addresses", item.addresses)
                        },
                        "uid = ? AND name = ?",
                        arrayOf(item.uid.toString(), item.name),
                    )
                    if (updated == 0) {
                        db.insertWithOnConflict(
                            TABLE,
                            null,
                            ContentValues().apply {
                                put("uid", item.uid)
                                put("name", item.name)
                                put("last_ts", item.lastTs)
                                put("count", item.count)
                                put("addresses", item.addresses)
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                }
                for (item in bytes) {
                    if (exists(db, item.uid, item.name)) {
                        // 增量更新：sent = sent + ?，避免把之前的累计值冲掉。
                        db.execSQL(
                            "UPDATE $TABLE SET sent = sent + ?, received = received + ? " +
                                    "WHERE uid = ? AND name = ?",
                            arrayOf<Any>(item.sent, item.received, item.uid, item.name),
                        )
                    } else {
                        // DNS 记录没跟上（或被清空了），这里补一行只有字节的记录。
                        db.insertWithOnConflict(
                            TABLE,
                            null,
                            ContentValues().apply {
                                put("uid", item.uid)
                                put("name", item.name)
                                put("last_ts", System.currentTimeMillis())
                                put("count", 0)
                                put("addresses", "")
                                put("sent", item.sent)
                                put("received", item.received)
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun exists(db: SQLiteDatabase, uid: Int, name: String): Boolean =
        runCatching {
            db.rawQuery(
                "SELECT 1 FROM $TABLE WHERE uid = ? AND name = ? LIMIT 1",
                arrayOf(uid.toString(), name),
            ).use { it.moveToFirst() }
        }.getOrDefault(false)

    private var lastContext: Context? = null

    /** 绑定一个 Context 用于 flush（服务启动 / 页面打开时调用一次即可）。 */
    fun attach(context: Context) {
        lastContext = context.applicationContext
    }

    /** 读某个应用的最近记录（按最近时间倒序）。 */
    fun query(context: Context, uid: Int, limit: Int = 200): List<Entry> {
        flush(context)
        val out = ArrayList<Entry>()
        runCatching {
            db(context).query(
                TABLE,
                arrayOf("name", "last_ts", "count", "addresses", "sent", "received"),
                "uid = ?",
                arrayOf(uid.toString()),
                null,
                null,
                "last_ts DESC",
                limit.toString(),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    out += Entry(
                        name = cursor.getString(0),
                        lastTs = cursor.getLong(1),
                        count = cursor.getInt(2),
                        addresses = cursor.getString(3) ?: "",
                        sent = cursor.getLong(4),
                        received = cursor.getLong(5),
                    )
                }
            }
        }
        return out
    }

    /** 清空某个应用的域名记录。 */
    fun clear(context: Context, uid: Int) {
        dropPending(uid)
        runCatching { db(context).delete(TABLE, "uid = ?", arrayOf(uid.toString())) }
    }

    /** 清空全部记录。 */
    fun clearAll(context: Context) {
        dropPending(null)
        runCatching { db(context).delete(TABLE, null, null) }
    }

    /** 清库时把还没落盘的缓冲一起丢掉，否则会「清完又冒出来」。 */
    @Synchronized
    private fun dropPending(uid: Int?) {
        if (uid == null) {
            pending.clear()
            pendingBytes.clear()
            return
        }
        pending.entries.removeAll { it.value.uid == uid }
        pendingBytes.entries.removeAll { it.value.uid == uid }
    }
}
