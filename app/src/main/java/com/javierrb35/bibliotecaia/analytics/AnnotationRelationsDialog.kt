package com.javierrb35.bibliotecaia.analytics

import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.javierrb35.bibliotecaia.data.*
import com.javierrb35.bibliotecaia.sync.ReadingPositionSafSync
import com.javierrb35.bibliotecaia.sync.SharedLibrary
import kotlinx.coroutines.*

/** Shared entry point, also callable by KnowledgeActivity after its branch is integrated. */
object AnnotationRelationsDialog {
    fun show(activity: AppCompatActivity, db: AppDatabase, anchorId: String? = null) {
        activity.lifecycleScope.launch {
            try {
                val data=withContext(Dispatchers.IO) {
                    db.withTransaction {
                        db.readingDao().allNotes() to db.readingAnalyticsEditDao().all().filter { it.kind=="ANNOTATION_RELATION" }
                    }
                }
                val notes=data.first.associateBy { it.id }
                val stored=data.second
                val active=stored.map { it to AnnotationRelation.decode(it.payload) }
                    .filter { (_,r)->r.visible(notes.keys) && (anchorId==null || anchorId==r.first || anchorId==r.second) }
                fun label(n:AnnotationEntity)=n.body.ifBlank { n.quote }.ifBlank { n.kind }.take(120)
                val labels=active.map { (_,r)->"${label(notes.getValue(r.first))} ↔ ${label(notes.getValue(r.second))}\n${r.reason}" }
                MaterialAlertDialogBuilder(activity).setTitle("Relaciones entre anotaciones")
                    .setItems((listOf("Añadir relación") + labels).toTypedArray()) { _,i->
                        if(i==0) {
                            fun second(first:AnnotationEntity) {
                                val others=notes.values.filter { it.id!=first.id }
                                pick(activity,"Segunda anotación",others,::label) { other->
                                    val link=AnnotationRelation.between(first.id,other.id,"Relación")
                                    val old=stored.firstOrNull { it.id==link.id }
                                    edit(activity,db,link,old) { show(activity,db,anchorId) }
                                }
                            }
                            val anchor=anchorId?.let { notes[it] }
                            if(anchor!=null) second(anchor)
                            else pick(activity,"Primera anotación",notes.values.toList(),::label,::second)
                        } else {
                            val (old,link)=active[i-1]
                            MaterialAlertDialogBuilder(activity).setTitle("Relación")
                                .setMessage(labels[i-1]).setNegativeButton("Cerrar",null)
                                .setPositiveButton("Editar") { _,_->edit(activity,db,link,old) { show(activity,db,anchorId) } }
                                .setNeutralButton("Eliminar") { _,_->
                                    MaterialAlertDialogBuilder(activity).setTitle("Eliminar vínculo")
                                        .setMessage("Las anotaciones se conservan.")
                                        .setNegativeButton("Cancelar",null).setPositiveButton("Eliminar") { _,_->
                                            save(activity,db,link.copy(deleted=true),old) { show(activity,db,anchorId) }
                                        }.show()
                                }.show()
                        }
                    }.setNegativeButton("Cerrar",null).show()
            } catch(e:CancellationException){throw e}
            catch(_:Exception){Toast.makeText(activity,"No se pudieron consultar las relaciones.",Toast.LENGTH_LONG).show()}
        }
    }
    private fun pick(activity:AppCompatActivity,title:String,notes:List<AnnotationEntity>,label:(AnnotationEntity)->String,selected:(AnnotationEntity)->Unit) {
        if(notes.isEmpty()){Toast.makeText(activity,"No hay otra anotación activa.",Toast.LENGTH_SHORT).show();return}
        val query=EditText(activity).apply{hint="Buscar texto de anotación"}
        MaterialAlertDialogBuilder(activity).setTitle(title).setView(query).setNegativeButton("Cancelar",null)
            .setPositiveButton("Buscar") { _,_->
                val q=query.text.toString().trim()
                val found=notes.filter { q.isEmpty() || it.body.contains(q,true) || it.quote.contains(q,true) }
                if(found.isEmpty()) Toast.makeText(activity,"Sin coincidencias.",Toast.LENGTH_SHORT).show()
                else MaterialAlertDialogBuilder(activity).setTitle(title).setItems(found.map(label).toTypedArray()) { _,i->selected(found[i]) }
                    .setNegativeButton("Cancelar",null).show()
            }.show()
    }
    private fun edit(activity:AppCompatActivity,db:AppDatabase,link:AnnotationRelation,old:ReadingAnalyticsEdit?,done:()->Unit) {
        val input=EditText(activity).apply{
            hint="Motivo del vínculo"; setText(old?.let { AnnotationRelation.decode(it.payload).reason }.orEmpty())
            filters=arrayOf(android.text.InputFilter.LengthFilter(2000))
        }
        val dialog=MaterialAlertDialogBuilder(activity).setTitle("Motivo").setView(input)
            .setNegativeButton("Cancelar",null).setPositiveButton("Guardar",null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                if(input.text.isBlank()) Toast.makeText(activity,"Indica un motivo.",Toast.LENGTH_SHORT).show()
                else { dialog.dismiss(); save(activity,db,link.copy(reason=input.text.toString().trim(),deleted=false),old,done) }
            }
        }
        dialog.show()
    }
    private fun save(activity:AppCompatActivity,db:AppDatabase,link:AnnotationRelation,old:ReadingAnalyticsEdit?,done:()->Unit) {
        activity.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    db.withTransaction {
                        if(!link.deleted) require(listOf(link.first,link.second).all {
                            db.readingDao().annotation(it)?.let { n->n.deletedAt==null } == true
                        })
                        db.readingAnalyticsEditDao().change(link.id,"ANNOTATION_RELATION",link.encode(),
                            ReadingPositionSafSync.deviceId(activity.applicationContext),old)
                    }
                }
                SharedLibrary.schedule(activity.applicationContext);done()
            } catch(e:CancellationException){throw e}
            catch(_:Exception){Toast.makeText(activity,"La relación o anotación cambió; vuelve a abrirla.",Toast.LENGTH_LONG).show()}
        }
    }
}
