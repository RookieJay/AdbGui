package com.adbgui.desktop.platform

import com.sun.jna.platform.win32.Ole32

/**
 * Drives [WinComDialog] to implement the three picker flows (open file, save file, pick folder).
 *
 * Returns the chosen paths — an empty list when the user cancels — and throws on failures that
 * happen *before* the dialog is shown, so [FileDialogs] can fall back to the legacy AWT/JFileChooser
 * dialog. Failures after `Show` never trigger a second dialog (that caused the old "two pickers
 * in a row" bug); they surface as an empty result instead.
 */
internal object WindowsFilePicker {

    enum class Mode { Open, Save, Folder }

    fun pick(
        title: String,
        mode: Mode,
        startDir: String?,
        defaultName: String?,
        pattern: String?,
        multi: Boolean,
    ): List<String> {
        // S_FALSE means COM was already initialized on this thread in this mode — only a
        // successful CoInitializeEx owns a matching CoUninitialize.
        val hrInit = Ole32.INSTANCE.CoInitializeEx(null, COINIT_APARTMENTTHREADED)
        val ownsCom = hrInit.toInt() == 0
        try {
            val dialog = if (mode == Mode.Save) WinComDialog.saveDialog() else WinComDialog.openDialog()
            dialog.use {
                it.setTitle(title)
                it.addOptions(optionsFor(mode, multi))
                pattern?.let(it::setFilter)
                if (!startDir.isNullOrBlank()) it.setFolder(startDir)
                // Pre-select the current file (open) / pre-fill the export name (save) so the
                // dialog lands *on* the path the app already knows about, not just its folder.
                if (mode != Mode.Folder && !defaultName.isNullOrBlank()) it.setFileName(defaultName)
                val showHr = it.show()
                if (showHr == WinComDialog.CANCELLED) return emptyList()
                if (showHr != WinComDialog.S_OK) {
                    throw IllegalStateException("IFileDialog::Show failed: hr=0x${showHr.toUInt().toString(16)}")
                }
                return it.results(multi)
            }
        } finally {
            if (ownsCom) Ole32.INSTANCE.CoUninitialize()
        }
    }

    private fun optionsFor(mode: Mode, multi: Boolean): Int = when (mode) {
        Mode.Open -> WinComDialog.FOS_FILEMUSTEXIST or WinComDialog.FOS_PATHMUSTEXIST or
            WinComDialog.FOS_NOCHANGEDIR or (if (multi) WinComDialog.FOS_ALLOWMULTISELECT else 0)
        Mode.Save -> WinComDialog.FOS_OVERWRITEPROMPT or WinComDialog.FOS_PATHMUSTEXIST or
            WinComDialog.FOS_NOCHANGEDIR
        Mode.Folder -> WinComDialog.FOS_PICKFOLDERS or WinComDialog.FOS_PATHMUSTEXIST or
            WinComDialog.FOS_NOCHANGEDIR
    }

    private const val COINIT_APARTMENTTHREADED = 2
}