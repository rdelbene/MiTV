package com.mitv.app

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/** "¿Quién está mirando?": elegir, crear, renombrar y borrar perfiles. */
class ProfilesActivity : BaseActivity() {

    private lateinit var row: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_profiles)
        row = findViewById(R.id.profiles_row)
        build()
    }

    private fun build() {
        row.removeAllViews()
        val active = Profiles.activeId(this)
        val inf = LayoutInflater.from(this)
        for (p in Profiles.all(this)) {
            val v = inf.inflate(R.layout.item_profile, row, false)
            val circle = v.findViewById<TextView>(R.id.pr_circle)
            circle.text = p.name.take(1).uppercase()
            circle.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(p.color) }
            v.findViewById<TextView>(R.id.pr_name).text = p.name
            v.findViewById<View>(R.id.pr_active).visibility = if (p.id == active) View.VISIBLE else View.INVISIBLE
            v.setOnClickListener { choose(p.id) }
            v.setOnLongClickListener { manage(p); true }
            v.setOnFocusChangeListener { x, has ->
                val s = if (has) 1.1f else 1f
                x.animate().scaleX(s).scaleY(s).setDuration(150).start()
            }
            row.addView(v)
            if (p.id == active) v.post { v.requestFocus() }
        }
        // Agregar perfil
        val add = inf.inflate(R.layout.item_profile, row, false)
        add.findViewById<TextView>(R.id.pr_circle).apply {
            text = "+"
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setStroke(4, 0x66FFFFFF); setColor(0x14FFFFFF) }
        }
        add.findViewById<TextView>(R.id.pr_name).text = "Agregar"
        add.findViewById<View>(R.id.pr_active).visibility = View.INVISIBLE
        add.setOnClickListener { nameDialog("Nuevo perfil", "") { Profiles.add(this, it); build() } }
        add.setOnFocusChangeListener { x, has -> val s = if (has) 1.1f else 1f; x.animate().scaleX(s).scaleY(s).setDuration(150).start() }
        row.addView(add)
    }

    private fun choose(id: String) {
        Profiles.setActive(this, id)
        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun manage(p: Profiles.Profile) {
        val opts = if (p.id.isEmpty()) arrayOf("Cambiar nombre") else arrayOf("Cambiar nombre", "Borrar perfil")
        AlertDialog.Builder(this)
            .setCustomTitle(menuTitle(this, p.name, "Cada perfil tiene sus favoritos, \"seguir viendo\" y control parental"))
            .setItems(opts) { _, w ->
                if (w == 0) nameDialog("Nombre del perfil", p.name) { Profiles.rename(this, p.id, it); build() }
                else AlertDialog.Builder(this).setTitle("¿Borrar \"${p.name}\" y sus datos?")
                    .setPositiveButton("Borrar") { _, _ -> Profiles.delete(this, p.id); build() }
                    .setNegativeButton("Cancelar", null).show()
            }.show()
    }

    private fun nameDialog(title: String, current: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply { setText(current); setSingleLine(); hint = "Ej: Chicos"; gravity = Gravity.START }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("Guardar") { _, _ -> input.text.toString().trim().takeIf { it.isNotEmpty() }?.let(onOk) }
            .setNegativeButton("Cancelar", null).show()
    }
}
