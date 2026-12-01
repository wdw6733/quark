package com.ww.quarkclean

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.Menu
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.view.MenuItem
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.SecureRandom

class MainActivity : AppCompatActivity() {

    private lateinit var store: SecureStore
    private lateinit var api: PanApi
    private lateinit var adapter: FileAdapter
    private lateinit var swipe: SwipeRefreshLayout
    private lateinit var crumbs: LinearLayout
    private lateinit var crumbScroll: HorizontalScrollView
    private lateinit var emptyView: View
    private lateinit var emptyText: TextView
    private lateinit var fab: ExtendedFloatingActionButton
    private data class Crumb(val fid: String, val name: String)
    private val stack = mutableListOf(Crumb("0", "全部文件"))
    private val currentFid get() = stack.last().fid
    private var searchKey: String? = null
    private var searchItem: MenuItem? = null

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (store.isLoggedIn) { goRoot(); refreshCapacity() } else finish()
        }

    private val pickFiles =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) uploadAll(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = SecureStore(this)
        api = PanApi(store)

        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        crumbs = findViewById(R.id.crumbs)
        crumbScroll = findViewById(R.id.crumbScroll)
        emptyView = findViewById(R.id.empty)
        emptyText = findViewById(R.id.emptyText)
        fab = findViewById(R.id.fabUpload)
        fab.setOnClickListener {
            if (searchKey != null) toast("先退出搜索，进入要上传到的文件夹")
            else pickFiles.launch(arrayOf("*/*"))
        }
        swipe = findViewById(R.id.swipe)
        swipe.setColorSchemeColors(ContextCompat.getColor(this, R.color.brand))
        adapter = FileAdapter(onClick = ::onItemClick, onMore = ::showActions)
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 6) fab.shrink() else if (dy < -6) fab.extend()
                }
            })
        }
        swipe.setOnRefreshListener {
            val k = searchKey
            if (k != null) runSearch(k) else load()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    searchKey != null -> exitSearch()
                    stack.size > 1 -> { stack.removeAt(stack.lastIndex); load() }
                    else -> finish()
                }
            }
        })

        if (store.isLoggedIn) { goRoot(); refreshCapacity() } else openLogin()
    }

    private fun openLogin() = loginLauncher.launch(Intent(this, LoginActivity::class.java))

    private fun handleError(e: Exception) {
        if (e is PanException) {
            toast(e.message ?: "出错了")
            if (e.message?.contains("登录") == true) { store.clear(); openLogin() }
        } else {
            toast("网络错误：${e.message}")
        }
    }

    // ---------- 浏览 ----------

    private fun goRoot() { stack.subList(1, stack.size).clear(); load() }

    private fun openDir(f: PanFile) {
        if (searchKey != null) { stack.subList(1, stack.size).clear() }
        stack.add(Crumb(f.id, f.name))
        load()
    }

    private fun refreshCapacity() {
        lifecycleScope.launch {
            api.capacity()?.let { c ->
                if (c.total > 0) supportActionBar?.subtitle = "已用 ${FileAdapter.humanSize(c.used)} / ${FileAdapter.humanSize(c.total)}"
            }
        }
    }

    private fun load() {
        val dir = currentFid
        searchKey = null
        adapter.showPath = false
        swipe.isRefreshing = true
        lifecycleScope.launch {
            try {
                val files = api.list(dir)
                if (dir != currentFid) return@launch
                renderCrumbs()
                show(files, "这个文件夹是空的")
            } catch (e: Exception) {
                handleError(e)
            } finally {
                swipe.isRefreshing = false
            }
        }
    }

    private fun onItemClick(f: PanFile) {
        if (f.isDir) {
            openDir(f)
            searchItem?.collapseActionView()
        } else showActions(f)
    }

    private fun show(files: List<PanFile>, emptyMsg: String) {
        adapter.submit(files)
        emptyText.text = emptyMsg
        emptyView.visibility = if (files.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun crumbView(text: String, active: Boolean, onClick: (() -> Unit)?): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setTextColor(ContextCompat.getColor(this@MainActivity, if (active) R.color.brand else R.color.text_sub))
            if (active) {
                setBackgroundResource(R.drawable.bg_icon_tile)
                backgroundTintList = android.content.res.ColorStateList.valueOf(
                    androidx.core.graphics.ColorUtils.setAlphaComponent(
                        ContextCompat.getColor(this@MainActivity, R.color.brand), 0x24
                    )
                )
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            onClick?.let { c -> setOnClickListener { c() } }
        }

    private fun sep() = ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron)
        imageTintList = android.content.res.ColorStateList.valueOf(
            ContextCompat.getColor(this@MainActivity, R.color.text_sub)
        )
        layoutParams = LinearLayout.LayoutParams(dp(16), dp(16))
    }

    private fun renderCrumbs() {
        crumbs.removeAllViews()
        stack.forEachIndexed { i, c ->
            if (i > 0) crumbs.addView(sep())
            val last = i == stack.lastIndex
            crumbs.addView(crumbView(c.name, last, if (last) null else ({
                stack.subList(i + 1, stack.size).clear(); load()
            })))
        }
        crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
    }

    private fun renderCrumbsText(t: String) {
        crumbs.removeAllViews()
        crumbs.addView(crumbView(t, true, null))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- 搜索 ----------

    private fun runSearch(key: String) {
        searchKey = key
        adapter.showPath = true
        swipe.isRefreshing = true
        renderCrumbsText("搜索「$key」")
        lifecycleScope.launch {
            try {
                val files = api.search(key)
                renderCrumbsText("搜索「$key」· ${files.size} 个结果")
                show(files, "没有找到「$key」")
            } catch (e: Exception) {
                handleError(e)
            } finally {
                swipe.isRefreshing = false
            }
        }
    }

    private fun exitSearch() {
        searchItem?.collapseActionView()
        load()
    }

    // ---------- 单个文件操作 ----------

    private fun showActions(f: PanFile) {
        val sheet = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_actions, null)
        FileAdapter.bindTile(v.findViewById(R.id.tile), v.findViewById(R.id.icon), FileType.of(f))
        v.findViewById<TextView>(R.id.title).text = f.name
        v.findViewById<TextView>(R.id.sub).text =
            if (f.isDir) "文件夹" else FileAdapter.humanSize(f.size)
        val rows = v.findViewById<LinearLayout>(R.id.rows)
        fun row(icon: Int, text: String, action: () -> Unit) {
            val r = LayoutInflater.from(this).inflate(R.layout.sheet_row, rows, false)
            r.findViewById<ImageView>(R.id.rowIcon).setImageResource(icon)
            r.findViewById<TextView>(R.id.rowText).text = text
            r.setOnClickListener { sheet.dismiss(); action() }
            rows.addView(r)
        }
        if (f.isDir) row(R.drawable.ic_folder, "打开") { openDir(f) }
        else row(R.drawable.ic_download, "下载到手机") { download(f) }
        row(R.drawable.ic_share, "分享链接") { askShare(f) }
        row(R.drawable.ic_edit, "重命名") { askRename(f) }
        row(R.drawable.ic_delete, "删除") { askDelete(f) }
        sheet.setContentView(v)
        sheet.show()
    }

    private fun download(f: PanFile) {
        lifecycleScope.launch {
            try {
                val link = api.dlink(f)
                val req = DownloadManager.Request(Uri.parse(link))
                    .addRequestHeader("Cookie", store.cookie ?: "")
                    .addRequestHeader("Referer", "https://pan.quark.cn/")
                    .addRequestHeader("User-Agent", PanApi.DOWNLOAD_UA)
                    .setTitle(f.name)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS, "夸克清爽版/${f.name}"
                    )
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                toast("已开始下载，看通知栏")
            } catch (e: Exception) {
                handleError(e)
            }
        }
    }

    // ---------- 分享 ----------

    private fun askShare(f: PanFile) {
        val labels = arrayOf("1 天", "7 天", "30 天", "永久")
        val days = intArrayOf(1, 7, 30, 0)
        MaterialAlertDialogBuilder(this)
            .setTitle("分享有效期")
            .setItems(labels) { _, i -> doShare(f, days[i], labels[i]) }
            .show()
    }

    private fun doShare(f: PanFile, days: Int, label: String) {
        val pwd = randomPwd()
        lifecycleScope.launch {
            try {
                val r = api.share(listOf(f), days, pwd)
                val text = if (r.pwd.isNullOrEmpty()) "链接：${r.link}\n文件：${f.name}"
                    else "链接：${r.link}?pwd=${r.pwd}\n提取码：${r.pwd}\n文件：${f.name}"
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("分享链接", text))
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("分享已创建（$label）")
                    .setMessage("$text\n\n已复制到剪贴板")
                    .setPositiveButton("发送给…") { _, _ ->
                        startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(Intent.EXTRA_TEXT, text),
                                "分享到"
                            )
                        )
                    }
                    .setNegativeButton("好", null)
                    .show()
            } catch (e: Exception) {
                handleError(e)
            }
        }
    }

    private fun randomPwd(): String {
        val chars = "abcdefghijkmnpqrstuvwxyz23456789"
        val rnd = SecureRandom()
        return (1..4).map { chars[rnd.nextInt(chars.length)] }.joinToString("")
    }

    // ---------- 上传 ----------

    private fun uploadAll(uris: List<Uri>) {
        val dir = currentFid
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            setPadding(48, 24, 48, 24)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("上传中…")
            .setView(bar)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            var ok = 0
            try {
                for ((i, uri) in uris.withIndex()) {
                    val (name, size) = withContext(Dispatchers.IO) { nameAndSize(uri) }
                    dialog.setTitle("上传 ${i + 1}/${uris.size}：$name")
                    api.upload(
                        parentFid = dir,
                        name = name,
                        size = size,
                        open = {
                            contentResolver.openInputStream(uri)
                                ?: throw PanException("读不到本地文件")
                        },
                        onProgress = { done, total ->
                            val p = if (total > 0) (done * 1000 / total).toInt() else 1000
                            runOnUiThread { bar.progress = p }
                        }
                    )
                    ok++
                }
                toast("上传完成：$ok 个文件")
            } catch (e: Exception) {
                handleError(e)
            } finally {
                dialog.dismiss()
                if (searchKey == null) load()
                refreshCapacity()
            }
        }
    }

    private fun nameAndSize(uri: Uri): Pair<String, Long> {
        var name = "upload_${System.currentTimeMillis()}"
        var size = -1L
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = c.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = c.getString(ni) ?: name
                if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
            }
        }
        if (size < 0) {
            size = contentResolver.openInputStream(uri)?.use { s ->
                var total = 0L
                val b = ByteArray(64 * 1024)
                while (true) { val r = s.read(b); if (r < 0) break; total += r }
                total
            } ?: 0L
        }
        return name to size
    }

    // ---------- 菜单 ----------

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        val item = menu.findItem(R.id.action_search)
        val sv = item.actionView as SearchView
        sv.queryHint = "搜索网盘文件"
        sv.maxWidth = Int.MAX_VALUE
        sv.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String): Boolean {
                if (query.isNotBlank()) runSearch(query.trim())
                sv.clearFocus()
                return true
            }
            override fun onQueryTextChange(newText: String) = false
        })
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem) = true
            override fun onMenuItemActionCollapse(i: MenuItem): Boolean {
                if (searchKey != null) load()
                return true
            }
        })
        searchItem = item
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_mkdir) { askMkdir(); return true }
        if (item.itemId == R.id.action_logout) {
            MaterialAlertDialogBuilder(this)
                .setTitle("退出登录？")
                .setMessage("会立即清除本机保存的登录信息")
                .setPositiveButton("退出") { _, _ ->
                    store.clear()
                    android.webkit.CookieManager.getInstance().removeAllCookies(null)
                    show(emptyList(), "")
                    toast("已退出，本地 Cookie 已清除")
                    openLogin()
                }
                .setNegativeButton("取消", null)
                .show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    // ---------- 新建 / 重命名 / 删除 ----------

    private fun inputDialog(title: String, init: String, ok: (String) -> Unit) {
        val box = com.google.android.material.textfield.TextInputLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0) }
        val et = com.google.android.material.textfield.TextInputEditText(box.context).apply { setText(init); setSingleLine(); selectAll() }
        box.addView(et)
        MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
            .setPositiveButton("确定") { _, _ -> et.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(ok) }
            .setNegativeButton("取消", null).show()
        et.requestFocus()
    }

    private fun askMkdir() {
        if (searchKey != null) { toast("先退出搜索"); return }
        inputDialog("新建文件夹", "") { name ->
            lifecycleScope.launch {
                try { api.mkdir(currentFid, name); toast("已创建"); load() } catch (e: Exception) { handleError(e) }
            }
        }
    }

    private fun askRename(f: PanFile) = inputDialog("重命名", f.name) { name ->
        if (name == f.name) return@inputDialog
        lifecycleScope.launch {
            try { api.rename(f, name); toast("已重命名"); refreshView() } catch (e: Exception) { handleError(e) }
        }
    }

    private fun askDelete(f: PanFile) {
        MaterialAlertDialogBuilder(this).setTitle("删除「${f.name}」？")
            .setMessage("会移到夸克网盘的回收站")
            .setPositiveButton("删除") { _, _ ->
                lifecycleScope.launch {
                    try { api.delete(listOf(f)); toast("已删除"); refreshView(); refreshCapacity() } catch (e: Exception) { handleError(e) }
                }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun refreshView() { val k = searchKey; if (k != null) runSearch(k) else load() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
