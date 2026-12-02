package com.ww.quarkclean

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.OpenableColumns
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.view.ActionMode
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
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
    private lateinit var prefs: android.content.SharedPreferences

    private data class Crumb(val id: String, val name: String)
    private val stack = mutableListOf(Crumb(Brand.ROOT_ID, "全部文件"))
    private val currentId get() = stack.last().id
    private var searchKey: String? = null
    private var searchItem: MenuItem? = null
    private var raw: List<PanFile> = emptyList()
    private var actionMode: ActionMode? = null

    /** 0 名称  1 修改时间（新在前）  2 大小（大在前） */
    private var sortMode: Int
        get() = prefs.getInt("sort", 1)
        set(v) { prefs.edit().putInt("sort", v).apply() }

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
        prefs = getSharedPreferences("ui", Context.MODE_PRIVATE)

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
        adapter = FileAdapter(
            onClick = ::onItemClick,
            onMore = ::showActions,
            onLongPress = { f -> startSelection(f) },
            onSelectionChanged = { n -> actionMode?.title = "已选 $n 项" },
        )
        findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = this@MainActivity.adapter
            itemAnimator = null
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (dy > 6) fab.shrink() else if (dy < -6) fab.extend()
                }
            })
        }
        swipe.setOnRefreshListener { refreshView() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    actionMode != null -> actionMode?.finish()
                    searchKey != null -> exitSearch()
                    stack.size > 1 -> { stack.removeAt(stack.lastIndex); load() }
                    else -> finish()
                }
            }
        })

        if (store.isLoggedIn) { goRoot(); refreshCapacity() } else openLogin()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && store.isLoggedIn) checkClipboard()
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
        if (searchKey != null) {
            stack.subList(1, stack.size).clear()
            Brand.crumbsFor(f)?.let { list ->
                list.dropLast(1).forEach { (id, name) -> stack.add(Crumb(id, name)) }
            }
            searchKey = null
            searchItem?.collapseActionView()
        }
        stack.add(Crumb(f.id, f.name))
        load()
    }

    private fun refreshCapacity() {
        lifecycleScope.launch {
            api.capacity()?.let { c ->
                if (c.total > 0) supportActionBar?.subtitle =
                    "已用 ${FileAdapter.humanSize(c.used)} / ${FileAdapter.humanSize(c.total)}"
            }
        }
    }

    private fun load() {
        val dir = currentId
        searchKey = null
        adapter.showPath = false
        swipe.isRefreshing = true
        renderCrumbs()
        lifecycleScope.launch {
            try {
                val files = api.list(dir)
                if (dir != currentId || searchKey != null) return@launch
                show(files, "这个文件夹是空的")
            } catch (e: Exception) {
                handleError(e)
            } finally {
                swipe.isRefreshing = false
            }
        }
    }

    private fun onItemClick(f: PanFile) {
        if (f.isDir) openDir(f) else showActions(f)
    }

    private fun sorted(list: List<PanFile>): List<PanFile> {
        val byKind = compareByDescending<PanFile> { it.isDir }
        val c = when (sortMode) {
            0 -> byKind.thenBy { it.name.lowercase() }
            2 -> byKind.thenByDescending { it.size }.thenBy { it.name.lowercase() }
            else -> byKind.thenByDescending { it.mtime }
        }
        return list.sortedWith(c)
    }

    private fun show(files: List<PanFile>, emptyMsg: String) {
        raw = files
        adapter.submit(if (searchKey != null) files else sorted(files))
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
        actionMode?.finish()
        searchKey = key
        adapter.showPath = true
        swipe.isRefreshing = true
        renderCrumbsText("搜索「$key」")
        lifecycleScope.launch {
            try {
                val files = api.search(key)
                if (searchKey != key) return@launch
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

    // ---------- 多选 ----------

    private fun startSelection(first: PanFile?) {
        if (actionMode != null) { first?.let { adapter.toggle(it) }; return }
        adapter.startSelect(first)
        fab.hide()
        swipe.isEnabled = false
        actionMode = startSupportActionMode(object : ActionMode.Callback {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                mode.menuInflater.inflate(R.menu.selection, menu)
                mode.title = "已选 ${adapter.selectedFiles().size} 项"
                return true
            }
            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false
            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                if (item.itemId == R.id.sel_all) { adapter.toggleAll(); return true }
                val files = adapter.selectedFiles()
                if (files.isEmpty()) { toast("先勾选文件"); return true }
                when (item.itemId) {
                    R.id.sel_download -> {
                        val only = files.filter { !it.isDir }
                        if (only.isEmpty()) toast("文件夹暂不支持直接下载，进去勾选文件")
                        else { downloadAll(only); mode.finish() }
                    }
                    R.id.sel_move -> askMove(files)
                    R.id.sel_share -> askShare(files)
                    R.id.sel_delete -> askDelete(files)
                }
                return true
            }
            override fun onDestroyActionMode(mode: ActionMode) {
                actionMode = null
                adapter.stopSelect()
                fab.show()
                swipe.isEnabled = true
            }
        })
    }

    private fun endSelection() { actionMode?.finish() }

    // ---------- 单个文件操作 ----------

    private fun showActions(f: PanFile) {
        val sheet = BottomSheetDialog(this)
        val v = LayoutInflater.from(this).inflate(R.layout.sheet_actions, null)
        FileAdapter.bindTile(v.findViewById(R.id.tile), v.findViewById(R.id.icon), FileType.of(f))
        v.findViewById<TextView>(R.id.title).text = f.name
        val where = Brand.locationOf(f)
        v.findViewById<TextView>(R.id.sub).text =
            (if (f.isDir) "文件夹" else FileAdapter.humanSize(f.size)) + if (where.isNotEmpty()) " · $where" else ""
        val rows = v.findViewById<LinearLayout>(R.id.rows)
        fun row(icon: Int, text: String, action: () -> Unit) {
            val r = LayoutInflater.from(this).inflate(R.layout.sheet_row, rows, false)
            r.findViewById<ImageView>(R.id.rowIcon).setImageResource(icon)
            r.findViewById<TextView>(R.id.rowText).text = text
            r.setOnClickListener { sheet.dismiss(); action() }
            rows.addView(r)
        }
        if (f.isDir) row(R.drawable.ic_folder, "打开") { openDir(f) }
        else row(R.drawable.ic_download, "下载到手机") { downloadAll(listOf(f)) }
        row(R.drawable.ic_share, "分享链接") { askShare(listOf(f)) }
        row(R.drawable.ic_move, "移动到…") { askMove(listOf(f)) }
        row(R.drawable.ic_edit, "重命名") { askRename(f) }
        row(R.drawable.ic_select_all, "多选") { startSelection(f) }
        row(R.drawable.ic_delete, "删除") { askDelete(listOf(f)) }
        sheet.setContentView(v)
        sheet.show()
    }

    // ---------- 下载 ----------

    private fun downloadAll(files: List<PanFile>) {
        lifecycleScope.launch {
            var ok = 0
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            for (f in files) {
                try {
                    val link = api.dlink(f)
                    val req = DownloadManager.Request(Uri.parse(link))
                        .setTitle(f.name)
                        .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "${Brand.DL_DIR}/${f.name}")
                    api.downloadHeaders().forEach { (k, v) -> req.addRequestHeader(k, v) }
                    dm.enqueue(req)
                    ok++
                } catch (e: Exception) {
                    handleError(e)
                    if (e is PanException && e.message?.contains("登录") == true) return@launch
                }
            }
            if (ok > 0) toast(if (files.size == 1) "已开始下载，看通知栏" else "已加入下载 $ok 个，看通知栏")
        }
    }

    // ---------- 分享 ----------

    private fun askShare(files: List<PanFile>) {
        val labels = arrayOf("1 天", "7 天", "30 天", "永久")
        val days = intArrayOf(1, 7, 30, 0)
        MaterialAlertDialogBuilder(this)
            .setTitle(if (files.size == 1) "分享有效期" else "分享 ${files.size} 项 · 有效期")
            .setItems(labels) { _, i -> doShare(files, days[i], labels[i]) }
            .show()
    }

    private fun doShare(files: List<PanFile>, days: Int, label: String) {
        val pwd = randomPwd()
        val title = if (files.size == 1) files[0].name else "${files[0].name} 等 ${files.size} 项"
        lifecycleScope.launch {
            try {
                val r = api.share(files, days, pwd)
                val text = if (r.pwd.isNullOrEmpty()) "链接：${r.link}\n文件：$title"
                    else "链接：${r.link}?pwd=${r.pwd}\n提取码：${r.pwd}\n文件：$title"
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("分享链接", text))
                lastClip = text
                endSelection()
                MaterialAlertDialogBuilder(this@MainActivity)
                    .setTitle("分享已创建（$label）")
                    .setMessage("$text\n\n已复制到剪贴板")
                    .setPositiveButton("发送给…") { _, _ ->
                        startActivity(Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "分享到"
                        ))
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

    // ---------- 转存分享链接 ----------

    private var lastClip: String?
        get() = prefs.getString("last_clip", null)
        set(v) { prefs.edit().putString("last_clip", v).apply() }

    private val pwdRe = Regex("""(?:pwd=|提取码[:：]?\s*|密码[:：]?\s*)([A-Za-z0-9]{4})""")

    private fun checkClipboard() {
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val text = try { cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() } catch (e: Exception) { null } ?: return
        if (text == lastClip || Brand.SHARE_RE.find(text) == null) return
        lastClip = text
        Snackbar.make(findViewById(R.id.swipe), "检测到${Brand.NAME}分享链接", Snackbar.LENGTH_LONG)
            .setAnchorView(fab)
            .setAction("转存") { askSaveShare(text) }
            .show()
    }

    private fun askSaveShare(prefill: String?) {
        val text = prefill ?: run {
            val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()?.takeIf { Brand.SHARE_RE.find(it) != null }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        fun field(hint: String, init: String): TextInputEditText {
            val l = TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle).apply { this.hint = hint }
            val e = TextInputEditText(l.context).apply { setText(init) }
            l.addView(e)
            box.addView(l, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            return e
        }
        val link = field("分享链接", Brand.SHARE_RE.find(text ?: "")?.value?.let { "https://$it" } ?: "")
        val pwd = field("提取码（没有就留空）", text?.let { pwdRe.find(it)?.groupValues?.get(1) } ?: "")
        val target = if (searchKey != null) stack.first() else stack.last()
        MaterialAlertDialogBuilder(this)
            .setTitle("转存到「${target.name}」")
            .setView(box)
            .setPositiveButton("转存") { _, _ ->
                val l = link.text?.toString()?.trim().orEmpty()
                val p = pwd.text?.toString()?.trim().orEmpty()
                if (Brand.SHARE_RE.find(l) == null) { toast("没认出${Brand.NAME}分享链接"); return@setPositiveButton }
                doSaveShare(l, p, target)
            }
            .setNeutralButton("换个位置") { _, _ ->
                val l = link.text?.toString()?.trim().orEmpty()
                val p = pwd.text?.toString()?.trim().orEmpty()
                pickFolder("转存到…", "存到这里", emptySet()) { id, name -> doSaveShare(l, p, Crumb(id, name)) }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doSaveShare(link: String, pwd: String, target: Crumb) {
        swipe.isRefreshing = true
        lifecycleScope.launch {
            try {
                val n = api.saveShare(link, pwd.ifEmpty { null }, target.id)
                toast("已转存 $n 项到「${target.name}」")
                if (target.id == currentId && searchKey == null) load()
                refreshCapacity()
            } catch (e: Exception) {
                handleError(e)
            } finally {
                swipe.isRefreshing = false
            }
        }
    }

    // ---------- 选择目标文件夹 ----------

    private fun pickFolder(title: String, okText: String, exclude: Set<String>, path: List<Crumb> = listOf(stack.first()), onPick: (String, String) -> Unit) {
        val here = path.last()
        lifecycleScope.launch {
            val dirs = try {
                api.list(here.id).filter { it.isDir && it.id !in exclude }.sortedBy { it.name.lowercase() }
            } catch (e: Exception) { handleError(e); return@launch }
            val names = mutableListOf<String>()
            if (path.size > 1) names += "⬆  返回上一级"
            names += dirs.map { "📁  ${it.name}" }
            MaterialAlertDialogBuilder(this@MainActivity)
                .setTitle("$title\n${path.joinToString(" / ") { it.name }}")
                .setItems(names.toTypedArray()) { _, i ->
                    val off = if (path.size > 1) 1 else 0
                    if (off == 1 && i == 0) pickFolder(title, okText, exclude, path.dropLast(1), onPick)
                    else { val d = dirs[i - off]; pickFolder(title, okText, exclude, path + Crumb(d.id, d.name), onPick) }
                }
                .setPositiveButton(okText) { _, _ -> onPick(here.id, here.name) }
                .setNeutralButton("新建文件夹") { _, _ ->
                    inputDialog("在「${here.name}」新建", "") { name ->
                        lifecycleScope.launch {
                            try { api.mkdir(here.id, name) } catch (e: Exception) { handleError(e) }
                            pickFolder(title, okText, exclude, path, onPick)
                        }
                    }
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun askMove(files: List<PanFile>) {
        val exclude = files.filter { it.isDir }.map { it.id }.toSet()
        pickFolder("移动 ${files.size} 项到…", "移到这里", exclude) { id, name ->
            if (id == currentId && searchKey == null) { toast("已经在这个文件夹里了"); return@pickFolder }
            swipe.isRefreshing = true
            lifecycleScope.launch {
                try {
                    api.move(files, id)
                    toast("已移动到「$name」")
                    endSelection()
                    refreshView()
                } catch (e: Exception) {
                    handleError(e)
                } finally {
                    swipe.isRefreshing = false
                }
            }
        }
    }

    // ---------- 上传 ----------

    private fun uploadAll(uris: List<Uri>) {
        val dir = currentId
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            setPadding(dp(24), dp(12), dp(24), dp(12))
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
                    bar.progress = 0
                    api.upload(
                        parentFid = dir,
                        name = name,
                        size = size,
                        open = { contentResolver.openInputStream(uri) ?: throw PanException("读不到本地文件") },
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
        when (item.itemId) {
            R.id.action_mkdir -> askMkdir()
            R.id.action_save_share -> askSaveShare(null)
            R.id.action_select -> if (adapter.itemCount > 0) startSelection(null) else toast("这里没有文件")
            R.id.action_sort -> askSort()
            R.id.action_logout -> MaterialAlertDialogBuilder(this)
                .setTitle("退出登录？")
                .setMessage("会立即清除本机保存的登录信息")
                .setPositiveButton("退出") { _, _ ->
                    store.clear()
                    android.webkit.CookieManager.getInstance().removeAllCookies(null)
                    supportActionBar?.subtitle = null
                    show(emptyList(), "")
                    toast("已退出，本地 Cookie 已清除")
                    openLogin()
                }
                .setNegativeButton("取消", null)
                .show()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun askSort() {
        val labels = arrayOf("名称", "修改时间（新→旧）", "大小（大→小）")
        MaterialAlertDialogBuilder(this)
            .setTitle("排序方式")
            .setSingleChoiceItems(labels, sortMode) { d, i ->
                sortMode = i
                if (searchKey == null) adapter.submit(sorted(raw))
                d.dismiss()
            }
            .show()
    }

    // ---------- 新建 / 重命名 / 删除 ----------

    private fun inputDialog(title: String, init: String, ok: (String) -> Unit) {
        val box = TextInputLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0) }
        val et = TextInputEditText(box.context).apply { setText(init); setSingleLine(); selectAll() }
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
                try { api.mkdir(currentId, name); toast("已创建"); load() } catch (e: Exception) { handleError(e) }
            }
        }
    }

    private fun askRename(f: PanFile) = inputDialog("重命名", f.name) { name ->
        if (name == f.name) return@inputDialog
        lifecycleScope.launch {
            try { api.rename(f, name); toast("已重命名"); refreshView() } catch (e: Exception) { handleError(e) }
        }
    }

    private fun askDelete(files: List<PanFile>) {
        val t = if (files.size == 1) "删除「${files[0].name}」？" else "删除选中的 ${files.size} 项？"
        MaterialAlertDialogBuilder(this).setTitle(t)
            .setMessage("会移到${Brand.NAME}网盘的回收站")
            .setPositiveButton("删除") { _, _ ->
                swipe.isRefreshing = true
                lifecycleScope.launch {
                    try {
                        api.delete(files); toast("已删除"); endSelection(); refreshView(); refreshCapacity()
                    } catch (e: Exception) { handleError(e) } finally { swipe.isRefreshing = false }
                }
            }
            .setNegativeButton("取消", null).show()
    }

    private fun refreshView() { val k = searchKey; if (k != null) runSearch(k) else load() }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
