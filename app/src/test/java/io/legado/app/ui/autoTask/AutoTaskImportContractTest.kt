package io.legado.app.ui.autoTask

import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import io.legado.app.ui.association.jsonImportType
import org.junit.Test
import java.io.File

class AutoTaskImportContractTest {

    @Test
    fun `automatic task import is routed from files and links`() {
        val base = projectFile(
            "src/main/java/io/legado/app/ui/association/BaseAssociationViewModel.kt"
        )
        val online = projectFile(
            "src/main/java/io/legado/app/ui/association/OnLineImportActivity.kt"
        )
        val file = projectFile(
            "src/main/java/io/legado/app/ui/association/FileAssociationActivity.kt"
        )
        val activity = projectFile(
            "src/main/java/io/legado/app/ui/autoTask/AutoTaskActivity.kt"
        )

        assertTrue(base.contains("map.containsKey(\"cron\") && map.containsKey(\"script\")"))
        assertEquals("autoTask", jsonImportType(mapOf("cron" to "0 * * * *", "script" to "test")))
        assertTrue(base.contains("successLive.postValue(type to uri.toString())"))
        assertTrue(online.contains("\"/autoTask\" -> showDialogFragment("))
        assertTrue(online.contains("\"/auto\" -> viewModel.determineType("))
        assertTrue(online.contains("\"autoTask\" -> showDialogFragment("))
        assertTrue(file.contains("\"autoTask\" -> showDialogFragment("))
        assertTrue(activity.contains("R.id.menu_import_local"))
        assertTrue(activity.contains("R.id.menu_import_on_line"))
    }

    private fun projectFile(pathInApp: String): String {
        return listOf(File(pathInApp), File("app/$pathInApp"))
            .firstOrNull { it.isFile }
            ?.readText()
            ?: error("Missing project file: $pathInApp")
    }
}
