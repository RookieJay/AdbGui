package com.adbgui.desktop.platform

import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * Native file/folder pickers. On Windows the modern common item dialog (`IFileOpenDialog` via
 * [WindowsFilePicker]) is used — the Explorer-style picker with a typeable breadcrumb address
 * bar. If COM interop is unavailable for any reason we fall back to AWT [FileDialog]
 * (file/save/multi) or Swing `JFileChooser` (folder-only), whose legacy "Look in:" dialog is
 * worse but always works.
 */
object FileDialogs {

    /** COM interop is 64-bit only (x64 calling convention); everything else stays on the legacy dialogs. */
    private val useModern: Boolean by lazy {
        System.getProperty("os.name").orEmpty().startsWith("Windows") &&
            System.getProperty("sun.arch.data.model") == "64"
    }

    /**
     * Open the native file-open dialog, auto-navigated to the directory of [currentPath] (its
     * parent if it points at a file). Returns the chosen absolute path, or `null` if the user
     * cancelled.
     */
    fun pickFile(title: String, currentPath: String?, filePattern: String? = null): String? {
        modernPick(title, WindowsFilePicker.Mode.Open, parentDirOf(currentPath), leafOf(currentPath), filePattern, multi = false)
            ?.let { return it.firstOrNull() }

        val dlg = FileDialog(Frame(), title, FileDialog.LOAD)
        parentDirOf(currentPath)?.let { dlg.directory = it }
        if (filePattern != null) dlg.file = filePattern  // AWT uses filename as a pattern filter hint
        dlg.isVisible = true
        val sel = dlg.file ?: return null
        return File(dlg.directory, sel).absolutePath
    }

    /**
     * Open the native save dialog, auto-navigated to the directory of [currentPath] (its
     * parent if it points at a file), with [defaultName] pre-filled as the filename (falling
     * back to the file name of [currentPath]). Returns the chosen absolute path, or `null` if
     * the user cancelled.
     */
    fun saveFile(title: String, defaultName: String? = null, currentPath: String? = null): String? {
        val initialName = defaultName ?: leafOf(currentPath)
        modernPick(title, WindowsFilePicker.Mode.Save, parentDirOf(currentPath), initialName, null, multi = false)
            ?.let { return it.firstOrNull() }

        val dlg = FileDialog(Frame(), title, FileDialog.SAVE)
        parentDirOf(currentPath)?.let { dlg.directory = it }
        if (initialName != null) dlg.file = initialName
        dlg.isVisible = true
        val sel = dlg.file ?: return null
        return File(dlg.directory, sel).absolutePath
    }

    /**
     * Open the native folder picker. The modern dialog uses `FOS_PICKFOLDERS`; the legacy
     * fallback is Swing `JFileChooser` in DIRECTORIES_ONLY (AWT has no folder-only mode).
     * Auto-navigates to [currentPath].
     */
    fun pickDirectory(title: String, currentPath: String?): String? {
        modernPick(title, WindowsFilePicker.Mode.Folder, parentDirOf(currentPath), null, null, multi = false)
            ?.let { return it.firstOrNull() }

        val chooser = javax.swing.JFileChooser()
        chooser.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        chooser.isAcceptAllFileFilterUsed = false
        chooser.dialogTitle = title
        chooser.approveButtonText = "Select folder"
        parentDirOf(currentPath)?.let { chooser.currentDirectory = java.io.File(it) }
        return if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
            chooser.selectedFile.absolutePath
        } else null
    }

    /**
     * Multi-select open dialog. Like [pickFile] but allows selecting several files at once
     * (Ctrl/Shift-click in the native dialog). Returns the chosen absolute paths, or `null`
     * if the user cancelled. Used for split-APK / multi-APK install in one `install-multiple` call.
     */
    fun pickFiles(title: String, filePattern: String? = null): List<String>? {
        modernPick(title, WindowsFilePicker.Mode.Open, null, null, filePattern, multi = true)
            ?.let { return it.ifEmpty { null } }

        val dlg = FileDialog(Frame(), title, FileDialog.LOAD)
        dlg.isMultipleMode = true
        if (filePattern != null) dlg.file = filePattern  // AWT uses filename as a pattern filter hint
        dlg.isVisible = true
        val files = dlg.files ?: return null
        return if (files.isEmpty()) null else files.map { it.absolutePath }
    }

    /** Modern picker result, or `null` when the caller should fall back to the legacy dialog.
     *  An empty list means the user cancelled — that must NOT trigger a second dialog. */
    private fun modernPick(
        title: String,
        mode: WindowsFilePicker.Mode,
        startDir: String?,
        defaultName: String?,
        pattern: String?,
        multi: Boolean,
    ): List<String>? {
        if (!useModern) return null
        // Throwable (not Exception): a broken COM call surfaces as JNA's Error; the app must
        // survive it and still show a usable picker.
        return try {
            WindowsFilePicker.pick(title, mode, startDir, defaultName, pattern, multi)
        } catch (t: Throwable) {
            System.err.println("[FileDialogs] modern picker failed, falling back to legacy dialog: $t")
            null
        }
    }

    /** The directory to open the dialog at: [path] itself if it's a dir, else its parent, walking up
     *  to the nearest directory that actually exists so a not-yet-created target (e.g. a recordings
     *  folder) still lands near the intended place instead of the OS default. */
    private fun parentDirOf(path: String?): String? {
        if (path.isNullOrBlank()) return null
        var dir: File? = File(path)
        if (dir != null && !dir.isDirectory) dir = dir.parentFile
        while (dir != null && !dir.isDirectory) dir = dir.parentFile
        return dir?.absolutePath
    }

    /** The file name of [path] when it's not a directory; used to pre-select/pre-fill it. */
    private fun leafOf(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val f = File(path)
        if (f.isDirectory) return null
        return f.name.ifBlank { null }
    }
}