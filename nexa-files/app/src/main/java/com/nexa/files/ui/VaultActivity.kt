package com.nexa.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.core.FileKind
import com.nexa.files.core.Fmt
import com.nexa.files.core.Media
import com.nexa.files.core.Scanner
import com.nexa.files.databinding.ActivityVaultBinding
import com.nexa.files.vault.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher

class VaultActivity : VaultBase() {
    private lateinit var b: ActivityVaultBinding
    private val adapter = VAdapter()
    private var folder = ""
    private var busy = false
    private var query = ""

    private class Item(val folder: String?, val entry: VaultEntry?)
    private class ImportItem(val name: String, val mime: String, val folder: String, val origin: String, val size: Long, val open: () -> InputStream, val deleteOriginal: () -> Boolean, val scanPath: String?)

    private val pickFiles = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        Vault.suppressAutoLock = false
        if (uris.isNotEmpty()) startImport(uris.map { u -> docItem(DocumentFile.fromSingleUri(this, u), u, folder) }.filterNotNull())
    }
    private val pickTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        Vault.suppressAutoLock = false
        if (uri != null) {
            val root = DocumentFile.fromTreeUri(this, uri) ?: return@registerForActivityResult
            val out = ArrayList<ImportItem>()
            fun walk(d: DocumentFile, prefix: String) {
                d.listFiles().forEach { c ->
                    if (c.isDirectory) walk(c, if (prefix.isEmpty()) c.name ?: "folder" else prefix + "/" + (c.name ?: "folder"))
                    else docItem(c, c.uri, prefix)?.let { out.add(it) }
                }
            }
            walk(root, joinFolder(folder, root.name ?: "folder"))
            startImport(out)
        }
    }
    private val pickDest = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        Vault.suppressAutoLock = false
        val ids = pendingRestore; pendingRestore = emptyList()
        if (uri != null && ids.isNotEmpty()) askRestore(uri, ids)
    }
    private var pendingRestore: List<String> = emptyList()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivityVaultBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.btnAuthBack.setOnClickListener { finish() }
        b.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        b.btnLock.setOnClickListener { Vault.lock() }
        b.btnMore.setOnClickListener { menu(it) }
        b.btnSelectAll.setOnClickListener { adapter.selectAllEntries() }
        b.fab.setOnClickListener { addMenu(it) }
        b.vaultSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(e: Editable?) { query = e.toString().trim(); rebuild() }
        })
        b.actRestore.setOnClickListener { restoreSelected() }
        b.actRename.setOnClickListener { renameSelected() }
        b.actMove.setOnClickListener { moveSelected() }
        b.actDelete.setOnClickListener { deleteSelected() }
        b.btnAuth.setOnClickListener { submitAuth() }
        b.btnBio.setOnClickListener { promptBioUnlock() }
        b.btnReset.setOnClickListener { resetVault() }
        b.editConfirm.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { submitAuth(); true } else false }
        b.editPass.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) { if (!Vault.exists()) updateStrength() }
            override fun afterTextChanged(e: Editable?) {}
        })
        Vault.unlocked.observe(this) { u -> if (u) showMain() else showAuth() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    b.paneMain.visibility != View.VISIBLE -> finish()
                    adapter.selected.isNotEmpty() -> { adapter.clear(); selectionUi() }
                    folder.isNotEmpty() -> { folder = folder.substringBeforeLast('/', ""); rebuild() }
                    else -> finish()
                }
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (Vault.isUnlocked()) showMain() else showAuth()
    }

    // ---------------------------------------------------------------- auth
    private fun showAuth() {
        b.paneMain.show(false); b.paneAuth.show(true)
        val creating = !Vault.exists()
        b.tilConfirm.show(creating); b.strength.show(creating)
        b.authTitle.setText(if (creating) R.string.vault_create_title else R.string.vault_unlock_title)
        b.authSub.setText(if (creating) R.string.vault_create_sub else R.string.vault_unlock_sub)
        b.authNote.setText(if (creating) R.string.vault_create_note else R.string.vault_unlock_note)
        b.btnAuth.setText(if (creating) R.string.vault_create_btn else R.string.vault_unlock_btn)
        b.btnReset.show(!creating)
        b.btnBio.show(!creating && Vault.hasBiometric() && bioAvailable())
        b.editPass.setText(""); b.editConfirm.setText("")
        b.authError.show(false)
        b.editPass.imeOptions = if (creating) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
        if (!creating) b.editPass.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { submitAuth(); true } else false }
        else b.editPass.setOnEditorActionListener(null)
        adapter.clear()
    }

    private fun updateStrength() {
        val pw = b.editPass.text.toString().toCharArray()
        b.strength.setText(when (PasswordRules.score(pw)) { 0 -> R.string.pw_weak; 1 -> R.string.pw_ok; else -> R.string.pw_strong })
    }

    private fun error(msg: String) { b.authError.text = msg; b.authError.show(true) }

    private fun setBusy(v: Boolean) { busy = v; b.btnAuth.isEnabled = !v; b.btnAuth.alpha = if (v) 0.5f else 1f }

    private fun submitAuth() {
        if (busy) return
        val pw = b.editPass.text.toString().toCharArray()
        b.authError.show(false)
        if (!Vault.exists()) {
            val cf = b.editConfirm.text.toString().toCharArray()
            if (PasswordRules.score(pw) == 0) { error(getString(R.string.pw_rules)); return }
            if (!pw.contentEquals(cf)) { error(getString(R.string.pw_mismatch)); return }
            setBusy(true)
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { try { Vault.create(pw); null } catch (e: Exception) { e } }
                setBusy(false)
                java.util.Arrays.fill(pw, '\u0000'); java.util.Arrays.fill(cf, '\u0000')
                if (r != null) error(getString(R.string.err_vault_create))
            }
        } else {
            setBusy(true)
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { try { Vault.unlock(pw); null } catch (e: VaultException) { e } catch (e: Exception) { VaultException(VaultException.Kind.IO, e.message) } }
                setBusy(false)
                java.util.Arrays.fill(pw, '\u0000')
                if (r != null) error(vaultMessage(r))
            }
        }
    }

    private fun vaultMessage(e: VaultException): String = when (e.kind) {
        VaultException.Kind.WRONG_PASSWORD -> getString(R.string.err_wrong_password)
        VaultException.Kind.LOCKED_OUT -> getString(R.string.err_locked_out, e.waitSeconds)
        VaultException.Kind.KEYSTORE_LOST -> getString(R.string.err_keystore_lost)
        VaultException.Kind.TAMPERED -> getString(R.string.err_tampered)
        else -> getString(R.string.err_generic)
    }

    private fun resetVault() {
        MaterialAlertDialogBuilder(this).setTitle(R.string.vault_reset_title).setMessage(R.string.vault_reset_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.vault_reset_btn) { _, _ ->
                inputDialog(getString(R.string.vault_reset_type), "", "DELETE") { t ->
                    if (t.trim() == "DELETE") lifecycleScope.launch { withContext(Dispatchers.IO) { Vault.reset() }; showAuth() } else toast(R.string.cancelled)
                }
            }.show()
    }

    // ----------------------------------------------------------- biometrics
    private fun bioAvailable() = BiometricManager.from(this).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    private fun promptBioUnlock() {
        val iv = Vault.bioReadIv() ?: return
        val c: Cipher? = try { KeystoreWrap.bioDecryptCipher(iv) } catch (e: Exception) { null }
        if (c == null) { Vault.bioDisable(); toast(R.string.bio_invalidated); showAuth(); return }
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.vault_unlock_title)).setNegativeButtonText(getString(R.string.use_password))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                val cipher = r.cryptoObject?.cipher ?: return
                lifecycleScope.launch {
                    val e = withContext(Dispatchers.IO) { try { Vault.bioUnlock(cipher); null } catch (e: VaultException) { e } }
                    if (e != null) error(vaultMessage(e))
                }
            }
        }).authenticate(info, BiometricPrompt.CryptoObject(c))
    }

    private fun toggleBio() {
        if (Vault.hasBiometric()) { Vault.bioDisable(); toast(R.string.bio_disabled); return }
        if (!bioAvailable()) { toast(R.string.bio_unavailable); return }
        val c = try { KeystoreWrap.bioEncryptCipher() } catch (e: Exception) { toast(R.string.bio_unavailable); return }
        val info = BiometricPrompt.PromptInfo.Builder().setTitle(getString(R.string.bio_enable)).setNegativeButtonText(getString(R.string.cancel))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG).build()
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(r: BiometricPrompt.AuthenticationResult) {
                try { Vault.bioEnable(r.cryptoObject!!.cipher!!); Prefs.vaultBiometric = true; toast(R.string.bio_enabled) } catch (e: Exception) { toast(R.string.err_generic) }
            }
        }).authenticate(info, BiometricPrompt.CryptoObject(c))
    }

    // ----------------------------------------------------------------- main
    private fun showMain() {
        b.paneAuth.show(false); b.paneMain.show(true)
        try { Vault.refresh() } catch (e: VaultException) { return }
        rebuild()
        val paths = intent.getStringArrayListExtra(EXTRA_PATHS)
        if (!paths.isNullOrEmpty()) {
            intent.removeExtra(EXTRA_PATHS)
            val items = ArrayList<ImportItem>()
            paths.forEach { p -> fileItems(File(p), folder, items) }
            startImport(items)
        }
    }

    private fun joinFolder(a: String, c: String) = if (a.isEmpty()) c else "$a/$c"

    private fun rebuild() {
        if (!Vault.isUnlocked()) return
        val all = Vault.list()
        val rows = ArrayList<Item>()
        if (query.isNotEmpty()) {
            all.filter { it.name.contains(query, true) }.forEach { rows.add(Item(null, it)) }
        } else {
            val prefix = if (folder.isEmpty()) "" else "$folder/"
            val subs = sortedSetOf<String>()
            all.forEach { e ->
                val f = e.folder
                if (f == folder) rows.add(Item(null, e))
                else if (f.startsWith(prefix) && f.length > prefix.length) subs.add(f.substring(prefix.length).substringBefore('/'))
            }
            rows.addAll(0, subs.map { Item(it, null) })
        }
        adapter.rows = rows
        b.empty.show(rows.isEmpty()); b.list.show(rows.isNotEmpty())
        b.folderPath.text = "/" + folder
        b.folderPath.show(query.isEmpty())
        val used = Vault.usedBytes()
        val st = Scanner.storage()
        b.vaultStatus.text = getString(R.string.vault_unlocked_status, all.size)
        b.vaultUsage.text = getString(R.string.vault_usage_fmt, Fmt.size(used), String.format("%.2f", if (st.total > 0) used * 100.0 / st.total else 0.0))
        b.vaultBar.progress = if (st.total > 0) (used * 1000 / st.total).toInt().coerceAtLeast(if (used > 0) 2 else 0) else 0
        selectionUi()
    }

    private fun selectionUi() {
        val n = adapter.selected.size
        b.actionBar.show(n > 0)
        b.btnSelectAll.show(n > 0)
        b.fab.show(n == 0)
        b.title.text = if (n > 0) getString(R.string.selected_fmt, n) else getString(R.string.vault_title)
        b.actRename.alpha = if (n == 1) 1f else 0.3f
        b.actRename.isEnabled = n == 1
    }

    private fun addMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, R.string.vault_add_files)
        m.menu.add(0, 2, 1, R.string.vault_add_folder)
        m.setOnMenuItemClickListener {
            Vault.suppressAutoLock = true
            when (it.itemId) { 1 -> pickFiles.launch(arrayOf("*/*")); 2 -> pickTree.launch(null) }
            true
        }
        m.show()
    }

    private fun menu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, R.string.change_password)
        m.menu.add(0, 2, 1, if (Vault.hasBiometric()) R.string.bio_disable else R.string.bio_enable)
        m.menu.add(0, 3, 2, R.string.vault_security_info)
        m.setOnMenuItemClickListener {
            when (it.itemId) { 1 -> changePassword(); 2 -> toggleBio(); 3 -> MaterialAlertDialogBuilder(this).setTitle(R.string.vault_security_info).setMessage(R.string.vault_security_text).setPositiveButton(R.string.ok, null).show() }
            true
        }
        m.show()
    }

    private fun changePassword() {
        inputDialog(getString(R.string.current_password), "", null, true) { old ->
            inputDialog(getString(R.string.new_password), "", null, true) { n1 ->
                inputDialog(getString(R.string.confirm_password), "", null, true) { n2 ->
                    if (n1 != n2) { toast(R.string.pw_mismatch); return@inputDialog }
                    if (PasswordRules.score(n1.toCharArray()) == 0) { toast(R.string.pw_rules); return@inputDialog }
                    lifecycleScope.launch {
                        val r = withContext(Dispatchers.IO) { try { Vault.changePassword(old.toCharArray(), n1.toCharArray()); null } catch (e: VaultException) { e } }
                        toast(if (r == null) getString(R.string.password_changed) else vaultMessage(r))
                    }
                }
            }
        }
    }

    // --------------------------------------------------------------- import
    private fun fileItems(f: File, folder: String, out: MutableList<ImportItem>) {
        if (f.isDirectory) f.listFiles()?.forEach { fileItems(it, joinFolder(folder, f.name), out) }
        else if (f.isFile) out.add(ImportItem(f.name, FileKind.mimeOf(f.name), folder, f.absolutePath, f.length(), { f.inputStream() }, { f.delete() }, f.absolutePath))
    }

    private fun docItem(d: DocumentFile?, uri: Uri, folder: String): ImportItem? {
        d ?: return null
        val name = d.name ?: return null
        return ImportItem(name, d.type ?: FileKind.mimeOf(name), folder, uri.toString(), d.length(),
            { contentResolver.openInputStream(uri) ?: throw IOException("cannot open") },
            { try { DocumentsContract.deleteDocument(contentResolver, uri) } catch (e: Exception) { false } }, null)
    }

    private fun startImport(items: List<ImportItem>) {
        if (items.isEmpty()) { toast(R.string.nothing_selected); return }
        val cb = CheckBox(this); cb.setText(R.string.vault_delete_originals); cb.isChecked = true
        val box = android.widget.FrameLayout(this); box.setPadding(dp(22), dp(8), dp(22), 0); box.addView(cb)
        MaterialAlertDialogBuilder(this).setTitle(R.string.vault_protect_title)
            .setMessage(getString(R.string.vault_protect_msg, items.size)).setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.vault_protect_btn) { _, _ -> runImport(items, cb.isChecked) }.show()
    }

    private fun runImport(items: List<ImportItem>, deleteOriginals: Boolean) {
        val cancel = AtomicBoolean(false)
        val pd = Progress(this, getString(R.string.vault_encrypting)) { cancel.set(true) }
        lifecycleScope.launch {
            var ok = 0; var removed = 0; var failed = 0; var notRemoved = 0
            val scan = ArrayList<String>()
            withContext(Dispatchers.IO) {
                val last = AtomicLong(0)
                for ((i, item) in items.withIndex()) {
                    if (cancel.get()) break
                    try {
                        item.open().use { ins ->
                            Vault.add(ins, item.name, item.mime, item.folder, item.origin, { d ->
                                val now = System.currentTimeMillis()
                                if (now - last.get() > 120) { last.set(now); runOnUiThread { pd.update(d, item.size, "${i + 1}/${items.size}  ${item.name}") } }
                            }, { cancel.get() })
                        }
                        ok++
                        if (deleteOriginals) { if (item.deleteOriginal()) { removed++; item.scanPath?.let { p -> scan.add(p) } } else notRemoved++ }
                    } catch (e: Exception) { if (!cancel.get()) failed++ }
                }
            }
            pd.dismiss()
            if (scan.isNotEmpty()) Media.scan(this@VaultActivity, scan)
            try { Vault.refresh() } catch (e: Exception) { }
            rebuild()
            val msg = StringBuilder(getString(R.string.vault_import_result, ok, removed))
            if (failed > 0) msg.append("\n").append(getString(R.string.failed_fmt, failed))
            if (notRemoved > 0) msg.append("\n").append(getString(R.string.vault_not_removed, notRemoved))
            MaterialAlertDialogBuilder(this@VaultActivity).setTitle(R.string.vault_title).setMessage(msg.toString()).setPositiveButton(R.string.ok, null).show()
        }
    }

    // --------------------------------------------------------- list actions
    private fun selectedEntries(): List<VaultEntry> = Vault.list().filter { it.id in adapter.selected }

    private fun restoreSelected() {
        val ids = selectedEntries().map { it.id }
        if (ids.isEmpty()) return
        pendingRestore = ids
        Vault.suppressAutoLock = true
        pickDest.launch(null)
    }

    private fun askRestore(tree: Uri, ids: List<String>) {
        val cb = CheckBox(this); cb.setText(R.string.vault_remove_after_restore); cb.isChecked = true
        val box = android.widget.FrameLayout(this); box.setPadding(dp(22), dp(8), dp(22), 0); box.addView(cb)
        MaterialAlertDialogBuilder(this).setTitle(R.string.vault_restore).setMessage(getString(R.string.vault_restore_msg, ids.size)).setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.vault_restore) { _, _ -> runRestore(tree, ids, cb.isChecked) }.show()
    }

    private fun runRestore(tree: Uri, ids: List<String>, remove: Boolean) {
        val dest = DocumentFile.fromTreeUri(this, tree) ?: return
        val cancel = AtomicBoolean(false)
        val pd = Progress(this, getString(R.string.vault_decrypting)) { cancel.set(true) }
        lifecycleScope.launch {
            var ok = 0; var failed = 0
            withContext(Dispatchers.IO) {
                for (id in ids) {
                    if (cancel.get()) break
                    val e = Vault.entry(id) ?: continue
                    var out: DocumentFile? = null
                    try {
                        out = dest.createFile(e.meta?.mime ?: "application/octet-stream", e.name) ?: throw IOException("create failed")
                        contentResolver.openOutputStream(out.uri)!!.use { os ->
                            Vault.export(id, os, { d -> runOnUiThread { pd.update(d, e.plainSize, e.name) } }, { cancel.get() })
                        }
                        if (out.length() != e.plainSize) throw IOException("size mismatch")
                        ok++
                        if (remove) Vault.delete(id)
                    } catch (ex: Exception) { out?.delete(); if (!cancel.get()) failed++ }
                }
            }
            pd.dismiss(); adapter.clear(); rebuild()
            toast(getString(R.string.vault_restore_result, ok) + (if (failed > 0) "  " + getString(R.string.failed_fmt, failed) else ""))
        }
    }

    private fun renameSelected() {
        val e = selectedEntries().singleOrNull() ?: return
        inputDialog(getString(R.string.rename), e.name) { n ->
            if (n.isNotBlank()) lifecycleScope.launch { withContext(Dispatchers.IO) { Vault.rename(e.id, n) }; adapter.clear(); rebuild() }
        }
    }

    private fun moveSelected() {
        val sel = selectedEntries(); if (sel.isEmpty()) return
        inputDialog(getString(R.string.vault_move_folder), folder, getString(R.string.vault_folder_hint)) { f ->
            lifecycleScope.launch { withContext(Dispatchers.IO) { sel.forEach { Vault.moveToFolder(it.id, f.replace('\\', '/').trim('/')) } }; adapter.clear(); rebuild() }
        }
    }

    private fun deleteSelected() {
        val sel = selectedEntries(); if (sel.isEmpty()) return
        confirm(getString(R.string.vault_delete_forever), getString(R.string.vault_delete_msg, sel.size)) {
            lifecycleScope.launch { withContext(Dispatchers.IO) { sel.forEach { Vault.delete(it.id) } }; adapter.clear(); rebuild() }
        }
    }

    private fun openEntry(e: VaultEntry) {
        if (e.corrupted) { toast(R.string.err_tampered); return }
        val ids = ArrayList<String>(); var idx = 0
        val kind = FileKind.of(e.name, false)
        if (kind == FileKind.IMAGE) {
            adapter.rows.mapNotNull { it.entry }.filter { !it.corrupted && FileKind.of(it.name, false) == FileKind.IMAGE }.forEach { ids.add(it.id) }
            idx = ids.indexOf(e.id).coerceAtLeast(0)
        } else ids.add(e.id)
        startActivity(Intent(this, VaultViewerActivity::class.java).putStringArrayListExtra(VaultViewerActivity.EXTRA_IDS, ids).putExtra(VaultViewerActivity.EXTRA_INDEX, idx))
    }

    private inner class VAdapter : RecyclerView.Adapter<VAdapter.VH>() {
        var rows: List<Item> = emptyList()
            set(v) { field = v; selected.retainAll(v.mapNotNull { it.entry?.id }.toSet()); notifyDataSetChanged() }
        val selected = LinkedHashSet<String>()
        fun clear() { selected.clear(); notifyDataSetChanged(); selectionUi() }
        fun selectAllEntries() { rows.forEach { r -> r.entry?.let { selected.add(it.id) } }; notifyDataSetChanged(); selectionUi() }

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.thumb); val name: TextView = v.findViewById(R.id.name)
            val sub: TextView = v.findViewById(R.id.sub); val check: ImageView = v.findViewById(R.id.check)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_file, p, false))
        override fun getItemCount() = rows.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val r = rows[i]
            if (r.folder != null) {
                h.name.text = r.folder; h.sub.text = getString(R.string.folder)
                Thumbs.iconStyle(h.thumb, R.drawable.ic_folder); h.check.show(false)
                h.itemView.setOnClickListener { if (adapter.selected.isEmpty()) { folder = joinFolder(folder, r.folder); rebuild() } }
                h.itemView.setOnLongClickListener(null)
            } else {
                val e = r.entry!!
                h.name.text = e.name
                h.sub.text = if (e.corrupted) getString(R.string.err_tampered) else Fmt.size(e.plainSize) + "  •  " + Fmt.date(e.meta!!.addedAt)
                Thumbs.iconStyle(h.thumb, if (e.corrupted) R.drawable.ic_info else FileKind.of(e.name, false).iconRes)
                h.check.show(e.id in selected)
                h.itemView.setOnClickListener {
                    if (selected.isNotEmpty()) { if (!selected.add(e.id)) selected.remove(e.id); notifyItemChanged(h.bindingAdapterPosition); selectionUi() } else openEntry(e)
                }
                h.itemView.setOnLongClickListener { if (!selected.add(e.id)) selected.remove(e.id); notifyItemChanged(h.bindingAdapterPosition); selectionUi(); true }
            }
        }
    }

    companion object { const val EXTRA_PATHS = "paths" }
}
