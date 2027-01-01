package fr.pimsync.prototype

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.view.View
import android.widget.Toast
import fr.pimsync.engine.JournalLock

/** Renomme en « data » le sous-dossier où les versions antérieures rangeaient le journal. */
object FolderTidy {
    /** Dit, avant le sélecteur d'Android, à quoi servira le dossier choisi (demande de Greg). */
    fun explain(activity: Activity, name: String, use: String, open: () -> Unit) {
        AlertDialog.Builder(activity).setTitle("Dossier $name")
            .setMessage("Choisis un dossier ou crée-le. PIMSync y range ses fichiers, dans un sous-dossier «\u00A0data\u00A0».\n\n$use\n\n" +
                "Dans l’écran suivant, ouvre le dossier voulu, ou crée-le avec « Nouveau dossier », puis touche « Utiliser ce dossier ».")
            .setPositiveButton("Continuer") { _, _ -> open() }
            .setNegativeButton("Annuler", null).show()
    }

    /** Dossier qui contient déjà autre chose : [use] seulement si l'utilisateur confirme. */
    fun confirmIfBusy(activity: Activity, files: SafOperationStore?, again: () -> Unit, use: () -> Unit) {
        if (!runCatching { files?.holdsOtherFiles() == true }.getOrDefault(false)) { use(); return }
        AlertDialog.Builder(activity).setTitle("Ce dossier contient déjà autre chose")
            .setMessage("PIMSync y ajouterait ses fichiers, dans un sous-dossier « data ». Un dossier réservé à PIMSync est plus clair.")
            .setPositiveButton("Choisir un autre dossier") { _, _ -> again() }
            .setNeutralButton("Utiliser quand même") { _, _ -> use() }
            .setNegativeButton("Annuler", null).show()
    }

    /** Affiche [row] seulement s'il y a quelque chose à ranger. */
    fun refresh(activity: Activity, row: View, files: () -> SafOperationStore?) {
        if (Build.VERSION.SDK_INT < 24) return
        Thread({
            val nested = runCatching { files()?.isNested() == true }.getOrDefault(false)
            activity.runOnUiThread { row.visibility = if (nested) View.VISIBLE else View.GONE }
        }, "pimsync-rangement").start()
    }

    fun ask(activity: Activity, name: String, files: () -> SafOperationStore?) {
        val who = if (name == "Commun") "Tous les téléphones, les tiens et ceux de tes proches," else "Tous tes téléphones"
        AlertDialog.Builder(activity).setTitle("Ranger le dossier $name ?")
            .setMessage("Son sous-dossier « ${if (name == "Commun") SafOperationStore.COMMON else SafOperationStore.PERSONAL} » s’appellera « data ». Rien n’est effacé.\n\n" +
                "$who doivent d’abord avoir cette version de PIMSync ou une plus récente : une version plus ancienne ne trouverait plus les données. " +
                "Attends que Syncthing soit à jour, et fais-le depuis un seul téléphone.")
            .setPositiveButton("Ranger") { _, _ ->
                Busy.thread("pimsync-rangement", "Rangement du dossier…") {
                    val result = runCatching { JournalLock.write { files()?.tidy() } }
                    activity.runOnUiThread {
                        Toast.makeText(activity, result.fold({ "Dossier rangé." }, { "Rangement incomplet : ${it.message ?: it.javaClass.simpleName}" }), Toast.LENGTH_LONG).show()
                        if (!activity.isDestroyed) activity.recreate()
                    }
                }
            }
            .setNegativeButton("Plus tard", null).show()
    }
}
