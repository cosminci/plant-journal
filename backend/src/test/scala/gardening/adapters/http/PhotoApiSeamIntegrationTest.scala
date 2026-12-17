package gardening.adapters.http

import cats.syntax.either.*
import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.domain.*
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoStore.ListPhotosResult
import gardening.usecases.PhotoManager
import gardening.usecases.PhotoManager.{AddPhotoResult, RemovePhotoResult}
import io.circe.parser.parse
import io.github.iltotore.iron.autoRefine
import ox.supervised
import scodec.bits.ByteVector
import squants.information.InformationConversions.*
import sttp.client3.*
import sttp.client3.testing.SttpBackendStub
import sttp.model.{HeaderNames, StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.ServerEndpoint
import sttp.tapir.server.netty.sync.{NettySyncServer, NettySyncServerOptions}
import sttp.tapir.server.stub.TapirStubInterpreter

import java.nio.file.Path
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import scala.util.chaining.*

class PhotoApiSeamIntegrationTest extends munit.FunSuite:

  // Multipart bodies don't round-trip through TapirStubInterpreter/SttpBackendStub in this tapir
  // version (binary parts decode as corrupt), so upload tests run against a real Netty server. All
  // upload scenarios share a single live server: starting/stopping a real Netty server per test
  // (as this suite used to) is dominated by Netty's graceful-shutdown wait, and multiplying that by
  // one test per scenario made this suite the single largest cost in the whole build.
  test("should handle photo upload status codes and side effects over a live server"):
    val date                                                    = Instant.parse("2026-01-01T00:00:00Z")
    val plantId                                                 = PlantId("p1")
    val photoUuid                                               = buildUuid(21)
    val photo                                                   = PlantPhoto(PhotoId(photoUuid), plantId, date)
    val jpegBytes                                               = Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)
    val pngBytes                                                = Array[Byte](0x89.toByte, 0x50, 0x4e, 0x47)
    val webpBytes                                               = Array[Byte](0x52, 0x49, 0x46, 0x46)
    val jpegContent                                             = PhotoContent(ByteVector(jpegBytes), Jpeg)
    val pngContent                                              = PhotoContent(ByteVector(pngBytes), Png)
    val addedJson                                               = s"""{"id":"$photoUuid","capturedAt":"$date"}"""
    val refs                                                    = Refs()
    val plantMissingKey                                         = "plant-missing"
    val storeFailureKey                                         = "store-failure"
    val uploadInProgressKey                                     = "upload-in-progress"
    val keyConflictKey                                          = "key-conflict"
    val addResultsByIdempotencyKey: Map[String, AddPhotoResult] = Map(
      "upload-1"          -> AddPhotoResult.Added(photo),
      "png-upload"        -> AddPhotoResult.Added(photo),
      "jpg-alias-upload"  -> AddPhotoResult.Added(photo),
      plantMissingKey     -> AddPhotoResult.PlantMissing,
      storeFailureKey     -> AddPhotoResult.AddFailed(RuntimeException("store down")),
      uploadInProgressKey -> AddPhotoResult.UploadInProgress,
      keyConflictKey      -> AddPhotoResult.KeyConflict
    )
    val endpoints = buildPhotoApi(refs, uploads = addResultsByIdempotencyKey)

    supervised:
      val binding =
        NettySyncServer(NettySyncServerOptions.customiseInterceptors.decodeFailureHandler(PhotoApi.decodeFailureHandler).options)
          .modifyConfig(_.noGracefulShutdown)
          .host("127.0.0.1")
          .port(0)
          .addEndpoints(endpoints)
          .start()
      try
        val jpegResponse = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = "upload-1")(binding.port)
        assertEquals(jpegResponse.code -> decodeJsonBody(jpegResponse), StatusCode.Created -> parseJson(addedJson))

        val pngResponse = uploadPhoto(plantId.value, pngBytes, contentType = "image/png", idempotencyKey = "png-upload")(binding.port)
        assertEquals(pngResponse.code -> decodeJsonBody(pngResponse), StatusCode.Created -> parseJson(addedJson))

        val jpgAliasResponse = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpg", idempotencyKey = "jpg-alias-upload")(binding.port)
        assertEquals(jpgAliasResponse.code -> decodeJsonBody(jpgAliasResponse), StatusCode.Created -> parseJson(addedJson))

        val webpResponse = uploadPhoto(plantId.value, webpBytes, contentType = "image/webp", idempotencyKey = "idem-1")(binding.port)
        assertEquals(webpResponse.code, StatusCode.UnsupportedMediaType)

        val bmpResponse = uploadPhoto(plantId.value, bytes = Array[Byte](1, 2), contentType = "image/bmp", idempotencyKey = "idem-1")(binding.port)
        val expectedUnsupported =
          StatusCode.UnsupportedMediaType -> parseJson("""{"message":"unsupported media type: only image/jpeg and image/png are accepted"}""")
        assertEquals(bmpResponse.code -> decodeJsonBody(bmpResponse), expectedUnsupported)

        val oversized         = Array.fill(maxUploadSize.toBytes.toInt + 1)(0.toByte)
        val oversizedResponse = uploadPhoto(plantId.value, oversized, contentType = "image/jpeg", idempotencyKey = "idem-1")(binding.port)
        val expectedOversized = StatusCode.PayloadTooLarge -> parseJson("""{"message":"photo exceeds the maximum upload size"}""")
        assertEquals(oversizedResponse.code -> decodeJsonBody(oversizedResponse), expectedOversized)

        val oversizedKey  = "a" * (2 * maxUploadSize.toBytes.toInt)
        val oversizedBody = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = oversizedKey)(binding.port)
        assertEquals(oversizedBody.code -> decodeJsonBody(oversizedBody), expectedOversized)

        val malformed = sendMalformedPhotoRequest(binding.port, plantId.value)
        assertEquals(malformed.code, StatusCode.BadRequest)

        val missingPlantResponse =
          uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = plantMissingKey)(binding.port)
        val expectedMissingPlant = StatusCode.NotFound -> parseJson("""{"message":"plant not found"}""")
        assertEquals(missingPlantResponse.code -> decodeJsonBody(missingPlantResponse), expectedMissingPlant)

        val failedResponse =
          uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = storeFailureKey)(binding.port)
        val expectedFailure = StatusCode.InternalServerError -> parseJson("""{"message":"photo could not be added"}""")
        assertEquals(failedResponse.code -> decodeJsonBody(failedResponse), expectedFailure)

        List(
          uploadInProgressKey -> """{"message":"photo upload already in progress"}""",
          keyConflictKey      -> """{"message":"upload key already in use"}"""
        ).foreach: (idempotencyKey, body) =>
          val response = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = idempotencyKey)(binding.port)
          assertEquals(response.code -> decodeJsonBody(response), StatusCode.Conflict -> parseJson(body))

        val expectedUploads = Vector(
          UploadCall(plantId, jpegContent, idempotencyKey = "upload-1"),
          UploadCall(plantId, pngContent, idempotencyKey = "png-upload"),
          UploadCall(plantId, jpegContent, idempotencyKey = "jpg-alias-upload"),
          UploadCall(plantId, jpegContent, plantMissingKey),
          UploadCall(plantId, jpegContent, storeFailureKey),
          UploadCall(plantId, jpegContent, uploadInProgressKey),
          UploadCall(plantId, jpegContent, keyConflictKey)
        )
        assertEquals(refs.uploads.get(), expectedUploads)
      finally binding.stop()

  test("should list photos for a plant"):
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val plantId   = PlantId("p1")
    val photoUuid = buildUuid(21)
    val photo     = PlantPhoto(PhotoId(photoUuid), plantId, date)
    val pageJson  = s"""{"photos":[{"id":"$photoUuid","capturedAt":"$date"}],"hasNextPage":false}"""
    val page      = ListPhotosResult.Read(PhotoPage(Vector(photo), hasNextPage = false))
    val server    = stubServer(buildPhotoApi(pages = Map((plantId -> PhotoWindow(offset = 0, size = 12)) -> page)))

    val response = sendGetRequest(path = s"/plants/${plantId.value}/photos", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Ok -> parseJson(pageJson))

  test("should delete a photo"):
    val photoUuid = buildUuid(21)
    val photoId   = PhotoId(photoUuid)
    val plantId   = PlantId("p1")
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val photo     = PlantPhoto(photoId, plantId, date)
    val refs      = Refs()
    val server    = stubServer(buildPhotoApi(refs, removeResult = RemovePhotoResult.Removed(photo)))

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should serve the original by default and the requested variant with its Content-Type"):
    val photoUuid   = buildUuid(21)
    val jpegBytes   = Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)
    val pngBytes    = Array[Byte](0x89.toByte, 0x50, 0x4e, 0x47)
    val jpegContent = PhotoContent(ByteVector(jpegBytes), Jpeg)
    val pngContent  = PhotoContent(ByteVector(pngBytes), Png)

    val photoId  = PhotoId(photoUuid)
    val contents = Map(
      (photoId -> PhotoVariant.Original)  -> PhotoReadResult.Read(jpegContent),
      (photoId -> PhotoVariant.Thumbnail) -> PhotoReadResult.Read(pngContent)
    )
    val server = stubServer(buildPhotoApi(contents = contents))
    val path   = s"/photos/$photoUuid/content"

    val responses = Vector(path, s"$path?variant=original", s"$path?variant=thumbnail").map { url =>
      val result = sendGetRequest(url, server)
      result.code -> result.header(HeaderNames.ContentType)
    }

    val original  = StatusCode.Ok -> "image/jpeg".some
    val thumbnail = StatusCode.Ok -> "image/png".some
    assertEquals(responses, Vector(original, original, thumbnail))

  test("should return the requested photo page"):
    val plantId = PlantId("p1")
    val page    = ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = true))
    val server  = stubServer(buildPhotoApi(pages = Map((plantId -> PhotoWindow(offset = 5, size = 10)) -> page)))

    val response = sendGetRequest(path = s"/plants/${plantId.value}/photos?offset=5&pageSize=10", server)

    val expected = StatusCode.Ok -> parseJson("""{"photos":[],"hasNextPage":true}""")
    assertEquals(response.code -> decodeJsonBody(response), expected)

  test("should return 400 for invalid photo listing parameters"):
    val plantId = PlantId("p1")
    val server  = stubServer(buildPhotoApi())

    val invalidOffsetStatus     = sendGetRequest(path = s"/plants/${plantId.value}/photos?offset=-1", server).code
    val zeroPageSizeStatus      = sendGetRequest(path = s"/plants/${plantId.value}/photos?pageSize=0", server).code
    val excessivePageSizeStatus = sendGetRequest(path = s"/plants/${plantId.value}/photos?pageSize=25", server).code

    assertEquals(invalidOffsetStatus, StatusCode.BadRequest)
    assertEquals(zeroPageSizeStatus, StatusCode.BadRequest)
    assertEquals(excessivePageSizeStatus, StatusCode.BadRequest)

  test("should reject malformed photo identifiers before calling the photo manager"):
    val refs   = Refs()
    val server = stubServer(buildPhotoApi(refs))

    val deleteStatus  = sendDeleteRequest(path = "/photos/not-a-uuid", server).code
    val contentStatus = sendGetRequest(path = "/photos/not-a-uuid/content", server).code

    assertEquals(deleteStatus, StatusCode.BadRequest)
    assertEquals(contentStatus, StatusCode.BadRequest)
    assertEquals(refs.removedIds.get(), Vector.empty)

  test("should return 400 for an unrecognized variant"):
    val photoUuid = buildUuid(21)
    val server    = stubServer(buildPhotoApi())

    val unrecognizedVariantStatus = sendGetRequest(path = s"/photos/${photoUuid}/content?variant=huge", server).code

    assertEquals(unrecognizedVariantStatus, StatusCode.BadRequest)

  test("should map a failed upload file read to the add failure"):
    val missing = Path.of("target", s"missing-upload-${UUID.randomUUID()}").toFile

    val readUploadResult = PhotoApi.readUpload(missing)

    assertEquals(readUploadResult, ApiError("photo could not be added").asLeft)

  test("should return 404 when removing an unknown photo"):
    val photoUuid = buildUuid(21)
    val photoId   = PhotoId(photoUuid)
    val refs      = Refs()
    val server    = stubServer(buildPhotoApi(refs))

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"photo not found"}"""))
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should return 500 when photo removal fails"):
    val photoUuid         = buildUuid(21)
    val photoId           = PhotoId(photoUuid)
    val refs              = Refs()
    val server            = stubServer(buildPhotoApi(refs, removeResult = RemovePhotoResult.RemoveFailed(RuntimeException("store down"))))
    val removeFailureBody = parseJson("""{"message":"photo could not be removed"}""")

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> removeFailureBody)
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should return 500 when listing photos fails"):
    val plantId = PlantId("p1")
    val pages   = Map((plantId -> PhotoWindow(offset = 0, size = 12)) -> ListPhotosResult.ReadFailed(RuntimeException("store down")))
    val server  = stubServer(buildPhotoApi(pages = pages))

    val response = sendGetRequest(path = s"/plants/${plantId.value}/photos", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> parseJson("""{"message":"photos could not be read"}"""))

  test("should return 404 when photo content is missing"):
    val photoUuid = buildUuid(21)
    val server    = stubServer(buildPhotoApi())

    val response = sendGetRequest(path = s"/photos/${photoUuid}/content", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"photo content not found"}"""))

  test("should return 500 when reading photo content fails"):
    val photoUuid       = buildUuid(21)
    val contents        = Map((PhotoId(photoUuid) -> PhotoVariant.Original) -> PhotoReadResult.ReadFailed(RuntimeException("store down")))
    val server          = stubServer(buildPhotoApi(contents = contents))
    val readFailureBody = parseJson("""{"message":"photo content could not be read"}""")

    val response = sendGetRequest(path = s"/photos/${photoUuid}/content", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> readFailureBody)

  private type TestServer = SttpBackend[Identity, Any]

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendMalformedPhotoRequest(port: Int, plantId: String) =
    basicRequest.post(uri"http://127.0.0.1:$port/plants/$plantId/photos")
      .multipartBody(multipart("idempotencyKey", "missing-file")).send(HttpClientSyncBackend())

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def uploadPhoto(plantId: String, bytes: Array[Byte], contentType: String, idempotencyKey: String)(port: Int) =
    basicRequest
      .post(uri"http://127.0.0.1:$port/plants/$plantId/photos")
      .multipartBody(multipart("file", bytes).contentType(contentType), multipart("idempotencyKey", idempotencyKey))
      .send(HttpClientSyncBackend())

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendGetRequest(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  @SuppressWarnings(Array("org.wartremover.warts.Any"))
  private def sendDeleteRequest(path: String, server: TestServer) =
    basicRequest.delete(Uri.unsafeParse(s"http://test$path")).send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)

  private def stubServer(endpoints: List[ServerEndpoint[Any, Identity]]) =
    TapirStubInterpreter(SttpBackendStub.synchronous).whenServerEndpointsRunLogic(endpoints).backend()

  private case class UploadCall(plant: PlantId, content: PhotoContent, idempotencyKey: String)

  final private case class Refs():
    val uploads    = AtomicReference(Vector.empty[UploadCall])
    val removedIds = AtomicReference(Vector.empty[PhotoId])

  private val maxUploadSize = 1.mebibytes

  @SuppressWarnings(Array("org.wartremover.warts.DefaultArguments"))
  private def buildPhotoApi(
      refs: Refs = Refs(),
      uploads: Map[String, AddPhotoResult] = Map.empty,
      removeResult: RemovePhotoResult = RemovePhotoResult.PhotoMissing,
      pages: Map[(PlantId, PhotoWindow), ListPhotosResult] = Map.empty,
      contents: Map[(PhotoId, PhotoVariant), PhotoReadResult] = Map.empty
  ) =
    val photos = new PhotoManager:
      override def add(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult =
        refs.uploads.updateAndGet(_ :+ UploadCall(plant, content, idempotencyKey))
        uploads.getOrElse(idempotencyKey, fail(s"unexpected upload key: $idempotencyKey"))
      override def remove(photo: PhotoId): RemovePhotoResult =
        refs.removedIds.updateAndGet(_ :+ photo).pipe(_ => removeResult)
      override def list(plant: PlantId, window: PhotoWindow): ListPhotosResult =
        pages.getOrElse(plant -> window, ListPhotosResult.ReadFailed(RuntimeException("no photos for the requested window")))
      override def readContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        contents.getOrElse(photo -> variant, PhotoReadResult.ContentMissing)
    PhotoApi.serverEndpoints(maxUploadSize)(using photos)
