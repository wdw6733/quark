package com.ww.quarkclean

import android.util.Base64
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class PanFile(
    val id: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    /** 秒 */
    val mtime: Long,
    /** 搜索结果里显示的位置，普通浏览为空 */
    val path: String = "",
)

class PanException(msg: String) : Exception(msg)

data class ShareResult(val link: String, val pwd: String?)

data class Capacity(val used: Long, val total: Long)

/** 直连夸克网盘网页版接口（drive-pc.quark.cn），带本地 Cookie。 */
class PanApi(private val store: SecureStore) {

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun url(path: String, q: Map<String, String> = emptyMap()): String {
        val all = linkedMapOf("pr" to "ucpro", "fr" to "pc", "uc_param_str" to "") + q
        return API + path + "?" + all.entries.joinToString("&") { "${it.key}=${enc(it.value)}" }
    }

    private fun get(path: String, q: Map<String, String> = emptyMap()) = request(url(path, q), null)
    private fun post(path: String, body: JSONObject, q: Map<String, String> = emptyMap()) = request(url(path, q), body.toString())

    private fun request(u: String, jsonBody: String?): JSONObject {
        val conn = URL(u).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Cookie", store.cookie ?: "")
        conn.setRequestProperty("User-Agent", PC_UA)
        conn.setRequestProperty("Referer", "https://pan.quark.cn/")
        conn.setRequestProperty("Origin", "https://pan.quark.cn")
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        if (jsonBody != null) {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
        }
        try {
            val code = conn.responseCode
            saveSetCookies(conn)
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            val json = try { JSONObject(body) } catch (e: Exception) {
                throw PanException("接口返回异常（HTTP $code）")
            }
            val status = json.optInt("status", code)
            val c = json.optInt("code", 0)
            if (code == 401 || status == 401 || c == 31001 || c == 31002) throw PanException("登录已失效，请重新登录")
            if (status >= 400 || c != 0) {
                throw PanException(json.optString("message").ifEmpty { "夸克返回错误 code=$c" })
            }
            return json
        } finally {
            conn.disconnect()
        }
    }

    private fun saveSetCookies(conn: HttpURLConnection) {
        val list = conn.headerFields.entries.firstOrNull { it.key.equals("Set-Cookie", true) }?.value ?: return
        val upd = mutableMapOf<String, String>()
        for (h in list) {
            val kv = h.substringBefore(";")
            val k = kv.substringBefore("=").trim()
            val v = kv.substringAfter("=", "").trim()
            if (k in KEEP_COOKIES && v.isNotEmpty()) upd[k] = v
        }
        store.mergeCookies(upd)
    }

    private fun parse(o: JSONObject): PanFile {
        val isDir = if (o.has("dir")) o.optBoolean("dir") else if (o.has("file")) !o.optBoolean("file") else o.optInt("file_type", 1) == 0
        val t = o.optLong("updated_at", o.optLong("l_updated_at", 0))
        return PanFile(
            id = o.optString("fid"),
            name = android.text.Html.fromHtml(o.optString("file_name"), 0).toString(),
            isDir = isDir,
            size = o.optLong("size"),
            mtime = if (t > 100_000_000_000L) t / 1000 else t,
        )
    }

    private fun parseList(a: JSONArray?): List<PanFile> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { parse(a.getJSONObject(it)) }
    }

    // ---------- 浏览 ----------
    suspend fun list(fid: String): List<PanFile> = withContext(Dispatchers.IO) {
        val out = mutableListOf<PanFile>()
        var page = 1
        while (true) {
            val j = get("/file/sort", mapOf(
                "pdir_fid" to fid, "_page" to page.toString(), "_size" to "100",
                "_fetch_total" to "1", "_fetch_sub_dirs" to "0",
                "_sort" to "file_type:asc,updated_at:desc",
                "fetch_all_file" to "1", "fetch_risk_file_name" to "1",
            ))
            val l = parseList(j.optJSONObject("data")?.optJSONArray("list"))
            out += l
            val total = j.optJSONObject("metadata")?.optInt("_total", 0) ?: 0
            if (l.isEmpty() || out.size >= total || page > 50) break
            page++
        }
        out
    }

    suspend fun search(key: String): List<PanFile> = withContext(Dispatchers.IO) {
        val j = get("/file/search", mapOf(
            "q" to key, "_page" to "1", "_size" to "100", "_fetch_total" to "1",
            "_sort" to "file_type:desc,updated_at:desc", "_is_hl" to "0",
        ))
        parseList(j.optJSONObject("data")?.optJSONArray("list"))
    }

    suspend fun capacity(): Capacity? = withContext(Dispatchers.IO) {
        try {
            val d = get("/member", mapOf("fetch_subscribe" to "false", "_ch" to "home", "fetch_identity" to "false")).optJSONObject("data")
            d?.let { Capacity(it.optLong("use_capacity"), it.optLong("total_capacity")) }
        } catch (e: Exception) { null }
    }

    // ---------- 文件管理 ----------
    suspend fun mkdir(parent: String, name: String) = withContext(Dispatchers.IO) {
        post("/file", JSONObject().put("pdir_fid", parent).put("file_name", name).put("dir_path", "").put("dir_init_lock", false))
        Unit
    }

    suspend fun rename(f: PanFile, newName: String) = withContext(Dispatchers.IO) {
        post("/file/rename", JSONObject().put("fid", f.id).put("file_name", newName)); Unit
    }

    suspend fun delete(files: List<PanFile>) = withContext(Dispatchers.IO) {
        val j = post("/file/delete", JSONObject().put("action_type", 2)
            .put("filelist", JSONArray(files.map { it.id })).put("exclude_fids", JSONArray()))
        j.optJSONObject("data")?.optString("task_id")?.takeIf { it.isNotEmpty() }?.let { waitTask(it) }
        Unit
    }

    suspend fun move(files: List<PanFile>, toFid: String) = withContext(Dispatchers.IO) {
        val j = post("/file/move", JSONObject().put("action_type", 1).put("to_pdir_fid", toFid)
            .put("filelist", JSONArray(files.map { it.id })).put("exclude_fids", JSONArray()))
        j.optJSONObject("data")?.optString("task_id")?.takeIf { it.isNotEmpty() }?.let { waitTask(it) }
        Unit
    }

    // ---------- 转存分享 ----------
    /** 把分享链接里的全部内容存到 toFid，返回转存的条目数 */
    suspend fun saveShare(link: String, passcode: String?, toFid: String): Int = withContext(Dispatchers.IO) {
        val pwdId = Brand.SHARE_RE.find(link)?.groupValues?.get(1) ?: throw PanException("不是夸克分享链接")
        val tk = post("/share/sharepage/token", JSONObject().put("pwd_id", pwdId).put("passcode", passcode ?: ""))
            .optJSONObject("data")?.optString("stoken")?.takeIf { it.isNotEmpty() }
            ?: throw PanException("提取码不对或分享已失效")
        val fids = mutableListOf<String>(); val tokens = mutableListOf<String>()
        var page = 1
        while (page <= 20) {
            val j = get("/share/sharepage/detail", mapOf(
                "pwd_id" to pwdId, "stoken" to tk, "pdir_fid" to "0", "force" to "0",
                "_page" to page.toString(), "_size" to "100", "_fetch_banner" to "0",
                "_fetch_share" to "0", "_fetch_total" to "1", "_sort" to "file_type:asc,updated_at:desc",
            ))
            val a = j.optJSONObject("data")?.optJSONArray("list") ?: JSONArray()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                fids += o.optString("fid"); tokens += o.optString("share_fid_token")
            }
            val total = j.optJSONObject("metadata")?.optInt("_total", 0) ?: 0
            if (a.length() == 0 || fids.size >= total) break
            page++
        }
        if (fids.isEmpty()) throw PanException("分享里没有文件")
        val r = post("/share/sharepage/save", JSONObject()
            .put("fid_list", JSONArray(fids)).put("fid_token_list", JSONArray(tokens))
            .put("to_pdir_fid", toFid).put("pwd_id", pwdId).put("stoken", tk)
            .put("pdir_fid", "0").put("scene", "link"))
        r.optJSONObject("data")?.optString("task_id")?.takeIf { it.isNotEmpty() }?.let { waitTask(it) }
        fids.size
    }

    private suspend fun waitTask(taskId: String): JSONObject {
        var i = 0
        var wait = 400L
        while (i < 30) {
            val j = get("/task", mapOf("task_id" to taskId, "retry_index" to i.toString()))
            val d = j.optJSONObject("data") ?: JSONObject()
            if (d.optInt("status") == 2) return d
            delay(wait); wait = (wait * 1.5).toLong().coerceAtMost(2000); i++
        }
        throw PanException("夸克处理超时，稍后刷新看看")
    }

    // ---------- 分享 ----------
    
    /** days: 0 永久 / 1 / 7 / 30 */
    suspend fun share(files: List<PanFile>, days: Int, pwd: String?): ShareResult = withContext(Dispatchers.IO) {
        val expired = when (days) { 1 -> 2; 7 -> 3; 30 -> 4; else -> 1 }
        val body = JSONObject()
            .put("fid_list", JSONArray(files.map { it.id }))
            .put("title", files.first().name)
            .put("url_type", if (pwd.isNullOrEmpty()) 1 else 2)
            .put("expired_type", expired)
        if (!pwd.isNullOrEmpty()) body.put("passcode", pwd)
        val taskId = post("/share", body).optJSONObject("data")?.optString("task_id")
            ?: throw PanException("创建分享失败")
        val shareId = waitTask(taskId).optString("share_id").ifEmpty { throw PanException("没拿到分享 ID") }
        val d = post("/share/password", JSONObject().put("share_id", shareId)).optJSONObject("data")
            ?: throw PanException("取分享链接失败")
        ShareResult(d.optString("share_url"), d.optString("passcode").ifEmpty { pwd })
    }

    // ---------- 下载 ----------
    fun downloadHeaders() = mapOf("Cookie" to (store.cookie ?: ""), "Referer" to "https://pan.quark.cn/", "User-Agent" to DOWNLOAD_UA)

    suspend fun dlink(file: PanFile): String = withContext(Dispatchers.IO) {
        val a = post("/file/download", JSONObject().put("fids", JSONArray(listOf(file.id)))).optJSONArray("data")
        a?.optJSONObject(0)?.optString("download_url")?.takeIf { it.isNotEmpty() }
            ?: throw PanException("没拿到下载地址")
    }

    // ---------- 上传 ----------
    suspend fun upload(
        parentFid: String,
        name: String,
        size: Long,
        open: () -> InputStream,
        onProgress: (Long, Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        // 1. 全文件 md5 / sha1（用于秒传）
        val md5 = MessageDigest.getInstance("MD5")
        val sha1 = MessageDigest.getInstance("SHA-1")
        open().use { ins ->
            val b = ByteArray(256 * 1024)
            while (true) { val r = ins.read(b); if (r < 0) break; md5.update(b, 0, r); sha1.update(b, 0, r) }
        }
        val md5Hex = md5.digest().toHex()
        val sha1Hex = sha1.digest().toHex()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val now = System.currentTimeMillis()

        // 2. 预上传
        val pre = post("/file/upload/pre", JSONObject()
            .put("ccp_hash_update", true).put("dir_name", "").put("file_name", name)
            .put("format_type", mime).put("l_created_at", now).put("l_updated_at", now)
            .put("pdir_fid", parentFid).put("size", size))
        val pd = pre.getJSONObject("data")
        val taskId = pd.getString("task_id")
        if (pd.optBoolean("finish")) { onProgress(size, size); return@withContext }

        // 3. 秒传
        val h = post("/file/update/hash", JSONObject().put("md5", md5Hex).put("sha1", sha1Hex).put("task_id", taskId))
        if (h.optJSONObject("data")?.optBoolean("finish") == true) { onProgress(size, size); return@withContext }

        // 4. 分片上传到 OSS
        val partSize = (pre.optJSONObject("metadata")?.optInt("part_size") ?: 0).takeIf { it > 0 } ?: (8 * 1024 * 1024)
        val bucket = pd.getString("bucket")
        val objKey = pd.getString("obj_key")
        val uploadId = pd.getString("upload_id")
        val authInfo = pd.getString("auth_info")
        val host = pd.getString("upload_url").substringAfter("://")
        val ossBase = "https://$bucket.$host/$objKey"
        val etags = mutableListOf<String>()
        var done = 0L
        open().use { ins ->
            val buf = ByteArray(partSize)
            var part = 1
            while (done < size || (size == 0L && part == 1)) {
                val n = readFully(ins, buf)
                if (n <= 0 && part > 1) break
                val date = gmtNow()
                val meta = "PUT\n\n$mime\n$date\nx-oss-date:$date\nx-oss-user-agent:$OSS_UA\n/$bucket/$objKey?partNumber=$part&uploadId=$uploadId"
                val auth = post("/file/upload/auth", JSONObject().put("auth_info", authInfo).put("auth_meta", meta).put("task_id", taskId))
                    .getJSONObject("data").getString("auth_key")
                val etag = retry(3) {
                    ossRequest("PUT", "$ossBase?partNumber=$part&uploadId=$uploadId", buf, maxOf(n, 0), mapOf(
                        "Authorization" to auth, "Content-Type" to mime, "x-oss-date" to date, "x-oss-user-agent" to OSS_UA,
                    )).first
                }
                etags += etag
                done += maxOf(n, 0)
                onProgress(done, size)
                part++
                if (n < partSize) break
            }
        }

        // 5. 合并
        val xml = buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<CompleteMultipartUpload>\n")
            etags.forEachIndexed { i, e -> append("<Part>\n<PartNumber>${i + 1}</PartNumber>\n<ETag>$e</ETag>\n</Part>\n") }
            append("</CompleteMultipartUpload>")
        }
        val xmlBytes = xml.toByteArray(Charsets.UTF_8)
        val contentMd5 = Base64.encodeToString(MessageDigest.getInstance("MD5").digest(xmlBytes), Base64.NO_WRAP)
        val cb = pd.optJSONObject("callback") ?: JSONObject()
        val cbJson = JSONObject().put("callbackUrl", cb.optString("callbackUrl")).put("callbackBody", cb.optString("callbackBody")).toString()
        val cbB64 = Base64.encodeToString(cbJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val date = gmtNow()
        val meta = "POST\n$contentMd5\napplication/xml\n$date\nx-oss-callback:$cbB64\nx-oss-date:$date\nx-oss-user-agent:$OSS_UA\n/$bucket/$objKey?uploadId=$uploadId"
        val auth = post("/file/upload/auth", JSONObject().put("auth_info", authInfo).put("auth_meta", meta).put("task_id", taskId))
            .getJSONObject("data").getString("auth_key")
        ossRequest("POST", "$ossBase?uploadId=$uploadId", xmlBytes, xmlBytes.size, mapOf(
            "Authorization" to auth, "Content-MD5" to contentMd5, "Content-Type" to "application/xml",
            "x-oss-callback" to cbB64, "x-oss-date" to date, "x-oss-user-agent" to OSS_UA,
        ))

        // 6. 完成
        post("/file/upload/finish", JSONObject().put("obj_key", objKey).put("task_id", taskId))
        Unit
    }

    private fun ossRequest(method: String, u: String, data: ByteArray, len: Int, headers: Map<String, String>): Pair<String, String> {
        val conn = URL(u).openConnection() as HttpURLConnection
        conn.connectTimeout = 20000
        conn.readTimeout = 120000
        conn.requestMethod = method
        conn.doOutput = true
        conn.setFixedLengthStreamingMode(len)
        conn.setRequestProperty("Referer", "https://pan.quark.cn/")
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        try {
            conn.outputStream.use { it.write(data, 0, len) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw PanException("上传失败（OSS $code）")
            return (conn.getHeaderField("ETag") ?: conn.getHeaderField("Etag") ?: "") to body
        } finally { conn.disconnect() }
    }

    private suspend fun <T> retry(times: Int, block: suspend () -> T): T {
        var last: Exception? = null
        repeat(times) { i ->
            try { return block() } catch (e: Exception) { last = e; delay(1000L * (i + 1)) }
        }
        throw last ?: PanException("上传失败")
    }

    private fun readFully(ins: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) { val r = ins.read(buf, off, buf.size - off); if (r < 0) break; off += r }
        return off
    }

    private fun gmtNow(): String = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("GMT") }.format(Date())

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    companion object {
        const val API = "https://drive-pc.quark.cn/1/clouddrive"
        const val PC_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) quark-cloud-drive/3.14.2 Chrome/112.0.5615.165 Electron/24.1.3.8 Safari/537.36 Channel/pckk_other_ch"
        const val DOWNLOAD_UA = PC_UA
        const val OSS_UA = "aliyun-sdk-js/6.6.1 Chrome 98.0.4758.80 on Windows 10 64-bit"
        val KEEP_COOKIES = setOf("__puus", "__pus", "__kp", "__kps", "__ktd", "__uid", "__sdid")
    }
}
