package com.ww.quarkclean

object Brand {
    const val NAME = "夸克"
    const val ROOT_ID = "0"
    const val DL_DIR = "夸克清爽版"
    val SHARE_RE = Regex("""pan\.quark\.cn/s/([A-Za-z0-9]+)""")

    /** 搜索结果里点开文件夹时，能否还原完整路径面包屑；夸克按 fid 浏览，无法还原 */
    fun locationOf(f: PanFile): String = f.path

    fun crumbsFor(f: PanFile): List<Pair<String, String>>? = null
}
