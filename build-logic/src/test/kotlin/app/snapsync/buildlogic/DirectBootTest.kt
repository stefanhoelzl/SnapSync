package app.snapsync.buildlogic

import kotlin.test.Test
import kotlin.test.assertEquals

class DirectBootTest {
    @Test
    fun `a component that starts before the first unlock is named, whatever its attributes' order`() {
        val manifest = """
            <manifest>
              <application android:name="app.snapsync.App">
                <activity android:name="app.snapsync.Main" android:exported="true"/>
                <receiver
                    android:name="lib.Boot"
                    android:directBootAware="true" />
                <service android:directBootAware="true" android:name="lib.Sync"/>
                <provider android:name="lib.Files" android:directBootAware="false"/>
              </application>
            </manifest>
        """.trimIndent()
        assertEquals(listOf("receiver lib.Boot", "service lib.Sync"), DirectBoot.aware(manifest))
    }
}
