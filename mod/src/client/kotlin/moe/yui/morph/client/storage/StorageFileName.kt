package moe.yui.morph.client.storage

/** 服务器地址为 null 时使用单人游戏的数据文件。 */
fun storageFileName(server: String?): String {
    if (server == null) return "singleplayer.json"
    val name = server.lowercase().replace(Regex("[^a-z0-9._-]"), "_")
    // 普通地址不会生成 @，保留名转义后也不会占用其他服务器的旧文件。
    return if (name == "settings" || name == "singleplayer") "@$name.json" else "$name.json"
}
