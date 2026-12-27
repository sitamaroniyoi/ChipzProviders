rootProject.name = "ChipzProviders"

// Setiap folder berisi build.gradle.kts otomatis jadi satu provider.
// Untuk menonaktifkan provider tanpa menghapusnya, masukkan namanya ke daftar ini.
val disabled = listOf<String>()

File(rootDir, ".").eachDir { dir ->
    if (!disabled.contains(dir.name) && File(dir, "build.gradle.kts").exists()) {
        include(dir.name)
    }
}

fun File.eachDir(block: (File) -> Unit) {
    listFiles()?.filter { it.isDirectory }?.forEach { block(it) }
}
