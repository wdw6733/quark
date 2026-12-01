package com.ww.quarkclean

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes

enum class FileType(@DrawableRes val icon: Int, @ColorRes val color: Int) {
    FOLDER(R.drawable.ic_folder, R.color.t_folder),
    IMAGE(R.drawable.ic_image, R.color.t_image),
    VIDEO(R.drawable.ic_video, R.color.t_video),
    AUDIO(R.drawable.ic_audio, R.color.t_audio),
    DOC(R.drawable.ic_doc, R.color.t_doc),
    ARCHIVE(R.drawable.ic_archive, R.color.t_archive),
    APK(R.drawable.ic_apk, R.color.t_apk),
    OTHER(R.drawable.ic_doc, R.color.t_other);

    companion object {
        fun of(f: PanFile): FileType {
            if (f.isDir) return FOLDER
            return when (f.name.substringAfterLast('.', "").lowercase()) {
                "jpg", "jpeg", "png", "gif", "webp", "heic", "bmp", "raw", "dng" -> IMAGE
                "mp4", "mkv", "mov", "avi", "flv", "wmv", "m4v", "ts", "rmvb", "webm" -> VIDEO
                "mp3", "flac", "wav", "aac", "m4a", "ogg", "ape", "wma" -> AUDIO
                "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "epub", "csv" -> DOC
                "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso" -> ARCHIVE
                "apk", "apks", "xapk" -> APK
                else -> OTHER
            }
        }
    }
}
