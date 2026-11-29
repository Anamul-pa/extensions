
version = 1

cloudstream {
    language = "hi"
    description = "DesiDubAnime CloudStream Extension"
    authors = listOf("Anamul")
    status = 1
    tvTypes = listOf("Anime")
    iconUrl = "https://www.desidubanime.me/favicon.ico"
}

dependencies {
    implementation(project(":"))
}
