package app.wakelark.play

/** A music app as the tests meet it: the named service's package, searchable unless [search] is false. */
internal fun testPlayApp(name: String, search: Boolean = true) =
    MusicServices.ALL.first { it.name == name }.let { PlayApp(it.pkg, name, it, handlesSearch = search && it.searchable) }
