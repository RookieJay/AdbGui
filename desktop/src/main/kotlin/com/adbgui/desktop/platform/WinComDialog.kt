package com.adbgui.desktop.platform

import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.W32APIOptions

/**
 * Raw COM binding for the Vista+ common item dialog (`IFileOpenDialog` / `IFileSaveDialog`) —
 * the modern Explorer-style picker with the breadcrumb address bar, as opposed to AWT's
 * [java.awt.FileDialog] which renders the legacy `GetOpenFileName` dialog on Windows.
 *
 * Every constant below was verified on the dev machine rather than recalled:
 * - CLSIDs read out of `HKCR\CLSID`: "File Open Dialog" = {DC1C5A9C-…} and "File Save Dialog"
 *   = {C0B4E2F3-…}. (The commonly quoted CLSID_FileSaveDialog {C0A651F5-…} is not registered
 *   here — verifying paid off.)
 * - IIDs and vtable declaration order from mingw-w64 `shobjidl.h` (`IFileDialog`,
 *   `IFileOpenDialog`, `IShellItem`, `IShellItemArray`).
 * - Every slot used below (Show, SetFileTypes, SetOptions/GetOptions, SetFolder, SetFileName,
 *   SetTitle, GetResult, GetResults, IShellItem::GetDisplayName, IShellItemArray::GetCount/
 *   GetItemAt) was exercised end-to-end by a probe that drives `Show` with window messages,
 *   covering open/save/folder and multi-select.
 *
 * jna-platform's COM helpers are IDispatch-oriented; raw vtable dispatch via [Function] is used
 * instead. `Show` is modal, so callers must invoke this on the thread that will own it.
 */
internal class WinComDialog private constructor(private val ptr: Pointer) : AutoCloseable {

    companion object {
        private val shell32 = Native.load("shell32", Shell32::class.java, W32APIOptions.DEFAULT_OPTIONS)

        private interface Shell32 : Library {
            fun SHCreateItemFromParsingName(
                path: WString,
                bindCtx: Pointer?,
                riid: Guid.GUID,
                ppv: PointerByReference,
            ): WinNT.HRESULT
        }

        private val CLSID_FILE_OPEN_DIALOG = Guid.GUID("DC1C5A9C-E88A-4dde-A5A1-60F82A20AEF7")
        private val CLSID_FILE_SAVE_DIALOG = Guid.GUID("C0B4E2F3-BA21-4773-8DBA-335EC946EB8B")
        private val IID_IFILE_OPEN_DIALOG = Guid.GUID("d57c7288-d4ad-4768-be02-9d969532d960")
        private val IID_IFILE_SAVE_DIALOG = Guid.GUID("84bccd23-5fde-4cdb-aea4-af64b83d78ab")
        private val IID_ISHELL_ITEM = Guid.GUID("43826d1e-e718-42ee-bc55-a1e261c37bfe")

        const val S_OK = 0
        val CANCELLED: Int = 0x800704C7.toInt()

        // IModalWindow (inherited by IFileDialog)
        private const val SLOT_SHOW = 3
        // IFileDialog — declaration order from shobjidl.h after IUnknown + IModalWindow::Show
        private const val SLOT_SET_FILE_TYPES = 4
        private const val SLOT_SET_OPTIONS = 9
        private const val SLOT_GET_OPTIONS = 10
        private const val SLOT_SET_FOLDER = 12
        private const val SLOT_SET_FILE_NAME = 15
        private const val SLOT_SET_TITLE = 17
        private const val SLOT_GET_RESULT = 20
        // IFileOpenDialog
        private const val SLOT_GET_RESULTS = 27
        // IShellItem
        private const val SLOT_GET_DISPLAY_NAME = 5
        // IShellItemArray
        private const val SLOT_ARRAY_GET_COUNT = 7
        private const val SLOT_ARRAY_GET_ITEM_AT = 8

        private const val CLSCTX_INPROC_SERVER = 1

        // FILEOPENDIALOGOPTIONS
        const val FOS_OVERWRITEPROMPT = 0x2
        const val FOS_NOCHANGEDIR = 0x8
        const val FOS_PICKFOLDERS = 0x20
        const val FOS_ALLOWMULTISELECT = 0x200
        const val FOS_PATHMUSTEXIST = 0x800
        const val FOS_FILEMUSTEXIST = 0x1000

        // SIGDN — display name kind: full file-system path
        private val SIGDN_FILESYSPATH: Int = 0x80058000.toInt()

        fun openDialog(): WinComDialog = create(CLSID_FILE_OPEN_DIALOG, IID_IFILE_OPEN_DIALOG)

        fun saveDialog(): WinComDialog = create(CLSID_FILE_SAVE_DIALOG, IID_IFILE_SAVE_DIALOG)

        private fun create(clsid: Guid.GUID, iid: Guid.GUID): WinComDialog {
            val ppv = PointerByReference()
            val hr = Ole32.INSTANCE.CoCreateInstance(clsid, null, CLSCTX_INPROC_SERVER, iid, ppv)
            if (hr.toInt() != S_OK || ppv.value == null) {
                throw IllegalStateException("CoCreateInstance failed: hr=0x${hr.toInt().toUInt().toString(16)}")
            }
            return WinComDialog(ppv.value!!)
        }

        private fun call(obj: Pointer, slot: Int, vararg args: Any?): Int {
            val vtable = obj.getPointer(0) ?: throw IllegalStateException("null vtable")
            val fnPtr = vtable.getPointer(slot.toLong() * Native.POINTER_SIZE)
                ?: throw IllegalStateException("null vtable slot $slot")
            val all = arrayOfNulls<Any?>(args.size + 1)
            all[0] = obj
            args.copyInto(all, 1)
            return Function.getFunction(fnPtr).invokeInt(all)
        }

        private fun release(obj: Pointer?) {
            if (obj != null) runCatching { call(obj, 2) } // IUnknown::Release
        }

        /** Navigate the dialog to [dir]; returns null if the path couldn't be turned into a shell item. */
        private fun shellItemFor(dir: String): Pointer? {
            val ppv = PointerByReference()
            val hr = shell32.SHCreateItemFromParsingName(WString(dir), null, IID_ISHELL_ITEM, ppv)
            if (hr.toInt() != S_OK) return null
            return ppv.value
        }
    }

    fun setTitle(title: String) {
        call(ptr, SLOT_SET_TITLE, WString(title))
    }

    /** OR [flags] into the dialog's current options. */
    fun addOptions(flags: Int) {
        val current = Memory(4L)
        checkHr(call(ptr, SLOT_GET_OPTIONS, current), "GetOptions")
        checkHr(call(ptr, SLOT_SET_OPTIONS, current.getInt(0) or flags), "SetOptions")
    }

    /** Restrict the picker to [pattern] (e.g. `*.apk`). Best-effort: a failure just leaves no filter. */
    fun setFilter(pattern: String) {
        val label = pattern.removePrefix("*.").substringBefore(';').uppercase()
        val nameMem = wideString("$label ($pattern)")
        val specMem = wideString(pattern)
        val filters = Memory(2L * Native.POINTER_SIZE)
        filters.setPointer(0, nameMem)
        filters.setPointer(Native.POINTER_SIZE.toLong(), specMem)
        call(ptr, SLOT_SET_FILE_TYPES, 1, filters)
    }

    /** Open the dialog at [dir] (of an existing directory). Best-effort; failures leave the default location. */
    fun setFolder(dir: String) {
        val item = shellItemFor(dir) ?: return
        try {
            call(ptr, SLOT_SET_FOLDER, item)
        } finally {
            release(item)
        }
    }

    fun setFileName(name: String) {
        call(ptr, SLOT_SET_FILE_NAME, WString(name))
    }

    /** Run the modal dialog owned by the foreground window. Returns the HRESULT of `Show`. */
    fun show(): Int {
        val owner = runCatching { User32.INSTANCE.GetForegroundWindow()?.pointer }.getOrNull()
        return call(ptr, SLOT_SHOW, owner)
    }

    /**
     * Read the chosen paths. With `multi` the results come from `GetResults`/`IShellItemArray`;
     * otherwise from `GetResult`. Extraction failures log and yield an empty list rather than
     * falling back to a second dialog.
     */
    fun results(multi: Boolean): List<String> {
        if (!multi) {
            val item = getResult() ?: return emptyList()
            try {
                return listOfNotNull(displayName(item))
            } finally {
                release(item)
            }
        }
        val array = getResults() ?: return emptyList()
        try {
            val countMem = Memory(4L)
            if (call(array, SLOT_ARRAY_GET_COUNT, countMem) != S_OK) return emptyList()
            val count = countMem.getInt(0)
            return (0 until count).mapNotNull { index ->
                val itemMem = Memory(Native.POINTER_SIZE.toLong())
                if (call(array, SLOT_ARRAY_GET_ITEM_AT, index, itemMem) != S_OK) return@mapNotNull null
                val item = itemMem.getPointer(0) ?: return@mapNotNull null
                try {
                    displayName(item)
                } finally {
                    release(item)
                }
            }
        } finally {
            release(array)
        }
    }

    private fun getResult(): Pointer? {
        val out = Memory(Native.POINTER_SIZE.toLong())
        if (call(ptr, SLOT_GET_RESULT, out) != S_OK) return null
        return out.getPointer(0)
    }

    private fun getResults(): Pointer? {
        val out = Memory(Native.POINTER_SIZE.toLong())
        if (call(ptr, SLOT_GET_RESULTS, out) != S_OK) return null
        return out.getPointer(0)
    }

    private fun displayName(item: Pointer): String? {
        val out = Memory(Native.POINTER_SIZE.toLong())
        if (call(item, SLOT_GET_DISPLAY_NAME, SIGDN_FILESYSPATH, out) != S_OK) return null
        val path = out.getPointer(0) ?: return null
        return try {
            path.getWideString(0)
        } finally {
            Ole32.INSTANCE.CoTaskMemFree(path)
        }
    }

    private fun checkHr(hr: Int, what: String) {
        if (hr != S_OK) throw IllegalStateException("$what failed: hr=0x${hr.toUInt().toString(16)}")
    }

    override fun close() {
        release(ptr)
    }

    private fun wideString(value: String): Memory {
        val mem = Memory((value.length + 1) * 2L)
        mem.setWideString(0, value)
        return mem
    }
}