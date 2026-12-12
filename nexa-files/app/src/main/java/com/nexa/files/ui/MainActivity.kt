package com.nexa.files.ui

import android.os.Bundle
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.nexa.files.R
import com.nexa.files.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {
    private lateinit var b: ActivityMainBinding
    private val tags = mapOf(R.id.nav_files to "files", R.id.nav_gallery to "gallery", R.id.nav_recent to "recent", R.id.nav_favorites to "fav")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.bottomNav.setOnItemSelectedListener { item -> show(item.itemId); true }
        if (savedInstanceState == null) show(R.id.nav_files)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.bottomNav.selectedItemId != R.id.nav_files) b.bottomNav.selectedItemId = R.id.nav_files else finish()
            }
        })
    }

    private fun show(id: Int) {
        val tag = tags[id] ?: return
        val fm = supportFragmentManager
        val existing = fm.findFragmentByTag(tag)
        val ft = fm.beginTransaction().setCustomAnimations(android.R.animator.fade_in, android.R.animator.fade_out)
        fm.fragments.forEach { if (it.tag != tag) ft.hide(it) }
        if (existing == null) ft.add(R.id.container, create(id), tag) else ft.show(existing)
        ft.commitAllowingStateLoss()
    }

    private fun create(id: Int): Fragment = when (id) {
        R.id.nav_gallery -> GalleryFragment()
        R.id.nav_recent -> RecentFragment()
        R.id.nav_favorites -> FavoritesFragment()
        else -> HomeFragment()
    }
}
