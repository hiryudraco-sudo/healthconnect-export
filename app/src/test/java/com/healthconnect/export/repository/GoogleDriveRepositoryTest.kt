package com.healthconnect.export.repository

import android.content.Context
import com.google.api.services.drive.Drive
import com.healthconnect.export.auth.DriveAuthorization
import com.healthconnect.export.auth.DriveSessionStore
import com.healthconnect.export.data.ExportConfig
import com.healthconnect.export.data.ExportFrequency
import com.healthconnect.export.data.HealthDataType
import com.healthconnect.export.testutil.FakeGoogleAuthProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.mockito.kotlin.*
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.junit.MockitoJUnitRunner
import java.io.File
import java.lang.reflect.Field

@RunWith(MockitoJUnitRunner.Silent::class)
class GoogleDriveRepositoryTest {
    @Mock
    private lateinit var mockContext: Context

    @Mock
    private lateinit var mockSession: DriveSessionStore

    @Mock
    private lateinit var mockDrive: Drive

    @Mock
    private lateinit var mockFiles: Drive.Files

    // Drive API request mocks
    @Mock
    private lateinit var mockListRequest: Drive.Files.List

    @Mock
    private lateinit var mockCreateRequest: Drive.Files.Create

    @Mock
    private lateinit var mockUpdateRequest: Drive.Files.Update

    // Response mocks
    @Mock
    private lateinit var mockFolderListResponse: com.google.api.services.drive.model.FileList

    @Mock
    private lateinit var mockFileListResponse: com.google.api.services.drive.model.FileList

    @Mock
    private lateinit var mockEmptyFolderListResponse: com.google.api.services.drive.model.FileList

    @Mock
    private lateinit var mockEmptyFileListResponse: com.google.api.services.drive.model.FileList

    @Mock
    private lateinit var mockFolderFile: com.google.api.services.drive.model.File

    @Mock
    private lateinit var mockExistingFile: com.google.api.services.drive.model.File

    @Mock
    private lateinit var mockCreatedFile: com.google.api.services.drive.model.File

    @Mock
    private lateinit var mockUpdatedFile: com.google.api.services.drive.model.File

    @Mock
    private lateinit var mockDeleteRequest: Drive.Files.Delete

    private lateinit var repo: GoogleDriveRepository
    private lateinit var repoSpy: GoogleDriveRepository

    private val authProvider = FakeGoogleAuthProvider()

    private val localTestFile = File("test.json")
    private val defaultConfig =
        ExportConfig(
            enabledTypes = setOf(HealthDataType.STEPS),
            frequency = ExportFrequency.DAILY,
            autoSyncDrive = false,
        )

    @Before
    fun setup() {
        repo = GoogleDriveRepository(mockContext, authProvider, mockSession)

        // Inject mock Drive via testDrive field
        val driveField: Field = GoogleDriveRepository::class.java.getDeclaredField("testDrive")
        driveField.isAccessible = true
        driveField.set(repo, mockDrive)

        repoSpy = spy(repo)
        // Default: an account is connected and Drive access is already granted
        whenever(mockSession.isConnected()).thenReturn(true)
        whenever(mockSession.connectedEmail()).thenReturn("test@example.com")

        // Setup Drive.Files chain
        whenever(mockDrive.files()).thenReturn(mockFiles)

        // Setup list request chain — all setters return this
        whenever(mockListRequest.setQ(any())).thenReturn(mockListRequest)
        whenever(mockListRequest.setSpaces(any())).thenReturn(mockListRequest)

        // Setup create request
        whenever(mockCreatedFile.id).thenReturn("new_file_id")

        // Setup update request
        whenever(mockUpdatedFile.id).thenReturn("updated_file_id")
        whenever(mockUpdateRequest.execute()).thenReturn(mockUpdatedFile)

        // Setup delete request (execute returns Void, default null is fine)
        whenever(mockFiles.delete(any())).thenReturn(mockDeleteRequest)

        // Setup folder response — default: folder exists
        val folderList = listOf(mockFolderFile)
        whenever(mockFolderFile.id).thenReturn("folder_id")
        whenever(mockFolderListResponse.files).thenReturn(folderList)

        // Setup empty responses
        whenever(mockEmptyFolderListResponse.files).thenReturn(emptyList())
        whenever(mockEmptyFileListResponse.files).thenReturn(emptyList())

        // Setup file responses — default: no existing file
        whenever(mockFileListResponse.files).thenReturn(listOf(mockExistingFile))
        whenever(mockExistingFile.id).thenReturn("existing_file_id")
    }

    @After
    fun tearDown() {
    }

    // ============================
    // Session Tests
    // ============================

    @Test
    fun `isSignedIn returns true when a session is stored`() {
        whenever(mockSession.isConnected()).thenReturn(true)

        assertTrue(repoSpy.isSignedIn())
    }

    @Test
    fun `isSignedIn returns false without a stored session`() {
        whenever(mockSession.isConnected()).thenReturn(false)

        assertFalse(repoSpy.isSignedIn())
    }

    @Test
    fun `connectedEmail returns the stored account email`() {
        whenever(mockSession.connectedEmail()).thenReturn("user@example.com")

        assertEquals("user@example.com", repoSpy.connectedEmail())
    }

    @Test
    fun `saveSession remembers the account email`() {
        repoSpy.saveSession("user@example.com")

        verify(mockSession).save("user@example.com")
    }

    @Test
    fun `clearSession forgets the account and the cached token`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Granted("token-1")
            assertEquals("token-1", repoSpy.accessToken())

            repoSpy.clearSession()
            verify(mockSession).clear()

            // A fresh token has to be requested again
            assertEquals("token-1", repoSpy.accessToken())
            assertEquals(2, authProvider.authorizeCalls)
        }
    }

    // ============================
    // accessToken() Tests
    // ============================

    @Test
    fun `accessToken returns null when Drive access is not granted`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Failed("denied")

            assertNull(repoSpy.accessToken())
        }
    }

    @Test
    fun `accessToken caches a granted token`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Granted("token-1")

            assertEquals("token-1", repoSpy.accessToken())
            assertEquals("token-1", repoSpy.accessToken())
            // Second call is served from the cache
            assertEquals(1, authProvider.authorizeCalls)
        }
    }

    @Test
    fun `accessToken forceRefresh bypasses the cache`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Granted("token-1")
            assertEquals("token-1", repoSpy.accessToken())

            authProvider.authorization = DriveAuthorization.Granted("token-2")

            assertEquals("token-2", repoSpy.accessToken(forceRefresh = true))
            assertEquals(2, authProvider.authorizeCalls)
        }
    }

    @Test
    fun `accessToken does not request consent by itself`() {
        runBlocking {
            authProvider.authorization =
                DriveAuthorization.ConsentRequired(mock<android.content.IntentSender>())

            assertNull(repoSpy.accessToken())
        }
    }

    // ============================
    // uploadFile() Tests
    // ============================

    @Test
    fun `uploadFile returns null when no account signed in`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Failed("not granted")

            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")

            assertNull(result)
            // Drive service should not be called at all
            verify(mockDrive, never()).files()
        }
    }

    @Test
    fun `uploadFile returns null when folder creation fails`() {
        runBlocking {

            // No existing folder → try to create → throws
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(mockEmptyFolderListResponse)

            val createFolderRequest = mock<Drive.Files.Create>()
            whenever(createFolderRequest.execute()).thenThrow(RuntimeException("Folder creation failed"))
            whenever(mockFiles.create(any())).thenReturn(createFolderRequest)

            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")

            assertNull(result)
            verify(mockFiles).create(any())
        }
    }

    @Test
    fun `uploadFile creates new file when no existing file`() {
        runBlocking {

            // First execute (findFolder): returns existing folder
            // Second execute (check existing files): returns empty list
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockFolderListResponse, // folder found
                mockEmptyFileListResponse, // no existing file
            )

            whenever(mockFiles.create(any(), any())).thenReturn(mockCreateRequest)
            whenever(mockCreateRequest.execute()).thenReturn(mockCreatedFile)

            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")

            assertEquals("new_file_id", result)
            verify(mockFiles).create(any(), any()) // creates new file
            verify(mockFiles, never()).delete(any()) // no existing files to delete
            verify(mockFiles, never()).update(any(), any(), any())
        }
    }

    @Test
    fun `uploadFile updates an existing JSON preserving its id`() {
        runBlocking {
            val local = File.createTempFile("health_2026-11-24", ".json")
            try {
                local.writeText("""{"date":"2026-11-24","steps":{"total_steps":42},"metadata":{}}""")
                whenever(mockFiles.list()).thenReturn(mockListRequest)
                whenever(mockListRequest.execute()).thenReturn(mockFolderListResponse, mockFileListResponse)
                val getRequest = mock<Drive.Files.Get>()
                whenever(mockFiles.get("existing_file_id")).thenReturn(getRequest)
                whenever(getRequest.executeMediaAsInputStream()).thenReturn(
                    """{"date":"2026-11-24","distance":{"total_distance_meters":100},"metadata":{}}""".byteInputStream(),
                )
                whenever(mockFiles.update(eq("existing_file_id"), any(), any())).thenReturn(mockUpdateRequest)
                val result = repoSpy.uploadFile(local, "HealthConnectExport/${local.name}")
                assertEquals("updated_file_id", result)
                verify(mockFiles, never()).delete(any())
                verify(mockFiles, never()).create(any(), any())
                verify(mockFiles).update(eq("existing_file_id"), any(), any())
            } finally {
                local.delete()
            }
        }
    }

    @Test
    fun `isolated Drive update retains Fit distance while refreshing Zepp metrics`() {
        runBlocking {
            // No network, Drive account, or personal health values: both API calls are mocks.
            val local = File.createTempFile("health_2026-12-25", ".json")
            try {
                local.writeText("""{"date":"2026-12-25","steps":{"total_steps":120,"records_count":6},"distance":{"total_distance_meters":900,"records_count":8},"metadata":{"export_timestamp":"new"},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"],"distance":["zepp"]}}}""")
                val historical = """{"date":"2026-12-25","steps":{"total_steps":100,"records_count":4},"distance":{"total_distance_meters":1500,"records_count":5},"metadata":{"export_timestamp":"old"},"provenance":{"selection_mode":"mixed_history","selected_source":null,"sources_by_type":{"steps":["zepp"],"distance":["fit"]}}}"""
                whenever(mockFiles.list()).thenReturn(mockListRequest)
                whenever(mockListRequest.execute()).thenReturn(mockFolderListResponse, mockFileListResponse)
                val getRequest = mock<Drive.Files.Get>()
                whenever(mockFiles.get("existing_file_id")).thenReturn(getRequest)
                whenever(getRequest.executeMediaAsInputStream()).thenReturn(historical.byteInputStream())
                var preparedUpload: String? = null
                whenever(mockFiles.update(eq("existing_file_id"), any(), any())).thenAnswer { call ->
                    val media = call.arguments[2] as com.google.api.client.http.FileContent
                    preparedUpload = media.file.readText()
                    mockUpdateRequest
                }

                assertEquals("updated_file_id", repoSpy.uploadFile(local, "HealthConnectExport/${local.name}"))
                val merged = kotlinx.serialization.json.Json.parseToJsonElement(preparedUpload!!).jsonObject
                assertEquals("120", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
                assertEquals("1500", merged.getValue("distance").jsonObject.getValue("total_distance_meters").jsonPrimitive.content)
                val provenance = merged.getValue("provenance").jsonObject
                assertEquals("mixed_history", provenance.getValue("selection_mode").jsonPrimitive.content)
                assertEquals("""["fit"]""", provenance.getValue("sources_by_type").jsonObject.getValue("distance").toString())
                // The fixture on disk stays unchanged; only a temporary upload body was generated.
                val localJson = kotlinx.serialization.json.Json.parseToJsonElement(local.readText()).jsonObject
                assertEquals("900", localJson.getValue("distance").jsonObject.getValue("total_distance_meters").jsonPrimitive.content)
                verify(mockFiles, never()).delete(any())
                verify(mockFiles, never()).create(any(), any())
            } finally {
                local.delete()
            }
        }
    }

    @Test
    fun `isolated Drive update keeps unknown-origin legacy metric`() {
        runBlocking {
            val local = File.createTempFile("health_2026-12-25", ".json")
            try {
                local.writeText("""{"date":"2026-12-25","steps":{"total_steps":500,"records_count":8},"metadata":{},"provenance":{"selection_mode":"explicit","selected_source":"zepp","sources_by_type":{"steps":["zepp"]}}}""")
                whenever(mockFiles.list()).thenReturn(mockListRequest)
                whenever(mockListRequest.execute()).thenReturn(mockFolderListResponse, mockFileListResponse)
                val getRequest = mock<Drive.Files.Get>()
                whenever(mockFiles.get("existing_file_id")).thenReturn(getRequest)
                whenever(getRequest.executeMediaAsInputStream()).thenReturn(
                    """{"date":"2026-12-25","steps":{"total_steps":300,"records_count":5},"metadata":{}}""".byteInputStream(),
                )
                var preparedUpload: String? = null
                whenever(mockFiles.update(eq("existing_file_id"), any(), any())).thenAnswer { call ->
                    preparedUpload = (call.arguments[2] as com.google.api.client.http.FileContent).file.readText()
                    mockUpdateRequest
                }

                assertEquals("updated_file_id", repoSpy.uploadFile(local, "HealthConnectExport/${local.name}"))
                val merged = kotlinx.serialization.json.Json.parseToJsonElement(preparedUpload!!).jsonObject
                assertEquals("300", merged.getValue("steps").jsonObject.getValue("total_steps").jsonPrimitive.content)
                assertEquals("mixed_history", merged.getValue("provenance").jsonObject.getValue("selection_mode").jsonPrimitive.content)
                assertEquals("null", merged.getValue("provenance").jsonObject.getValue("selected_source").toString())
            } finally {
                local.delete()
            }
        }
    }

    @Test
    fun `uploadFile refuses ambiguous duplicates without deleting anything`() {
        runBlocking {
            val file1 = mock<com.google.api.services.drive.model.File>()
            val file2 = mock<com.google.api.services.drive.model.File>()
            val multiFileResponse = mock<com.google.api.services.drive.model.FileList>()
            whenever(multiFileResponse.files).thenReturn(listOf(file1, file2))
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(mockFolderListResponse, multiFileResponse)
            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")
            assertNull(result)
            verify(mockFiles, never()).delete(any())
            verify(mockFiles, never()).create(any(), any())
            verify(mockFiles, never()).update(any(), any(), any())
        }
    }

    @Test
    fun `uploadFile returns null on exception`() {
        runBlocking {

            whenever(mockFiles.list()).thenThrow(RuntimeException("Network error"))

            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")

            assertNull(result)
        }
    }

    // ============================
    // syncFiles() Tests
    // ============================

    @Test
    fun `syncFiles returns list of ids for multiple files`() {
        runBlocking {

            val file1 = File("health_2026-05-24.json")
            val file2 = File("health_2026-05-25.json")

            // First uploadFile call: list() called 2 times (findFolder + findFile)
            // Second uploadFile call: list() called 2 more times
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockFolderListResponse, // findFolder (1st call)
                mockEmptyFileListResponse, // findFile (1st call)
                mockFolderListResponse, // findFolder (2nd call)
                mockEmptyFileListResponse, // findFile (2nd call)
            )

            whenever(mockFiles.create(any(), any())).thenReturn(mockCreateRequest)
            whenever(mockCreateRequest.execute()).thenReturn(mockCreatedFile)

            val results = repoSpy.syncFiles(listOf(file1, file2))

            assertEquals(2, results.size)
            assertEquals("new_file_id", results[0])
            assertEquals("new_file_id", results[1])
            verify(mockFiles, times(2)).create(any(), any())
        }
    }

    @Test
    fun `syncFiles with empty list returns empty list`() {
        runBlocking {
            val results = repoSpy.syncFiles(emptyList())

            assertTrue(results.isEmpty())
            // No Drive calls should be made
            verify(mockDrive, never()).files()
        }
    }

    @Test
    fun `syncFiles with no account returns list of nulls`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Failed("not granted")

            val results = repoSpy.syncFiles(listOf(File("test.json"), File("test2.json")))

            assertEquals(2, results.size)
            assertNull(results[0])
            assertNull(results[1])
            verify(mockDrive, never()).files()
        }
    }

    // ============================
    // listDriveFiles() Tests
    // ============================

    @Test
    fun `listDriveFiles returns empty list when no account`() {
        runBlocking {
            authProvider.authorization = DriveAuthorization.Failed("not granted")

            val result = repoSpy.listDriveFiles()

            assertTrue(result.isEmpty())
            verify(mockDrive, never()).files()
        }
    }

    @Test
    fun `listDriveFiles returns empty when no folder on drive`() {
        runBlocking {

            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(mockEmptyFolderListResponse)

            val result = repoSpy.listDriveFiles()

            assertTrue(result.isEmpty())
        }
    }

    @Test
    fun `listDriveFiles returns file names when folder exists`() {
        runBlocking {

            val file1 = mock<com.google.api.services.drive.model.File>()
            whenever(file1.name).thenReturn("health_2026-05-24.json")
            val file2 = mock<com.google.api.services.drive.model.File>()
            whenever(file2.name).thenReturn("health_2026-05-25.json")
            val fileListResponse = mock<com.google.api.services.drive.model.FileList>()
            whenever(fileListResponse.files).thenReturn(listOf(file1, file2))

            // First execute: findFolder → returns folder
            // Second execute: list files → returns files
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockFolderListResponse,
                fileListResponse,
            )

            val result = repoSpy.listDriveFiles()

            assertEquals(2, result.size)
            assertEquals("health_2026-05-24.json", result[0])
            assertEquals("health_2026-05-25.json", result[1])
        }
    }

    @Test
    fun `listDriveFiles returns empty on exception`() {
        runBlocking {

            whenever(mockFiles.list()).thenThrow(RuntimeException("Network error"))

            val result = repoSpy.listDriveFiles()

            assertTrue(result.isEmpty())
        }
    }

    // ============================
    // Edge Cases
    // ============================

    @Test
    fun `uploadFile creates folder when does not exist`() {
        runBlocking {

            // Folder doesn't exist → create folder → then check files
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockEmptyFolderListResponse, // no existing folder
                mockEmptyFileListResponse, // no existing file
            )

            val createFolderResponse = mock<com.google.api.services.drive.model.File>()
            whenever(createFolderResponse.id).thenReturn("new_folder_id")
            val createFolderRequest = mock<Drive.Files.Create>()
            whenever(createFolderRequest.execute()).thenReturn(createFolderResponse)
            whenever(mockFiles.create(any())).thenReturn(createFolderRequest)
            whenever(mockFiles.create(any(), any())).thenReturn(mockCreateRequest)
            whenever(mockCreateRequest.execute()).thenReturn(mockCreatedFile)

            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")

            assertEquals("new_file_id", result)
            // Verify folder was created
            verify(mockFiles).create(any()) // folder creation
            verify(mockFiles).create(any(), any()) // file creation
        }
    }

    @Test
    fun `uploadFile retains remote file if the existing JSON cannot be read`() {
        runBlocking {
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(mockFolderListResponse, mockFileListResponse)
            val getRequest = mock<Drive.Files.Get>()
            whenever(mockFiles.get("existing_file_id")).thenReturn(getRequest)
            whenever(getRequest.executeMediaAsInputStream()).thenThrow(RuntimeException("Drive download failed"))
            val result = repoSpy.uploadFile(localTestFile, "HealthConnectExport/test.json")
            assertNull(result)
            verify(mockFiles, never()).delete(any())
            verify(mockFiles, never()).create(any(), any())
            verify(mockFiles, never()).update(any(), any(), any())
        }
    }

    @Test
    fun `listDriveFiles exception after folder found, returns empty`() {
        runBlocking {

            // Folder found but subsequent file list throws
            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockFolderListResponse, // folder found (first execute)
            )
            // Second list() call throws
            val mockListRequest2 = mock<Drive.Files.List>()
            whenever(mockListRequest2.setQ(any())).thenReturn(mockListRequest2)
            whenever(mockListRequest2.setSpaces(any())).thenReturn(mockListRequest2)
            whenever(mockListRequest2.execute()).thenThrow(RuntimeException("List files failed"))
            // Second files().list() returns the throwing mock
            whenever(mockFiles.list()).thenReturn(mockListRequest, mockListRequest2)

            val result = repoSpy.listDriveFiles()

            assertTrue(result.isEmpty())
        }
    }

    @Test
    fun `uploadFile with special characters in filename uses escaped query`() {
        runBlocking {
            val specialFile = File("health_2026-05-24(+1).json")

            whenever(mockFiles.list()).thenReturn(mockListRequest)
            whenever(mockListRequest.execute()).thenReturn(
                mockFolderListResponse, // folder found
                mockEmptyFileListResponse, // no existing file
            )

            whenever(mockFiles.create(any(), any())).thenReturn(mockCreateRequest)
            whenever(mockCreateRequest.execute()).thenReturn(mockCreatedFile)

            val result = repoSpy.uploadFile(specialFile, "HealthConnectExport/health_2026-05-24(+1).json")

            assertEquals("new_file_id", result)
            // Verify the Drive query contains the filename with special chars
            argumentCaptor<String>().apply {
                verify(mockListRequest, atLeast(1)).setQ(capture())
                assertTrue(lastValue.contains("health_2026-05-24(+1).json"))
            }
            verify(mockFiles).create(any(), any())
        }
    }
}
