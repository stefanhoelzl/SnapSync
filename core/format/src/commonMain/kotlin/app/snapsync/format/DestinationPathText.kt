package app.snapsync.format

import app.snapsync.domain.upload.DestinationPath

/** The path of an upload's URL, without its query — what a row records and a returned job is matched by. */
object DestinationPathText {
    fun of(url: String): DestinationPath = DestinationPath(
        "/" + url.substringAfter("://").substringAfter('/', missingDelimiterValue = "").substringBefore('?'),
    )
}
