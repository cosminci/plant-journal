package gardening.adapters.http

import cats.syntax.either.*
import cats.syntax.option.*
import gardening.TestIds.buildUuid
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoStore.ListPhotosResult
import gardening.usecases.PhotoManager.{AddPhotoResult, RemovePhotoResult}
import gardening.domain.*
import gardening.domain.plants.*
import gardening.usecases.PhotoManager
import gardening.domain.plants.PhotoMediaType.*
import io.circe.parser.parse
import io.github.iltotore.iron.autoRefine
import ox.supervised
import scodec.bits.ByteVector
import squants.information.InformationConversions.*
import sttp.client3.testing.SttpBackendStub
import sttp.client3.{HttpClientSyncBackend, Response, SttpBackend, UriContext, basicRequest, multipart}
import sttp.model.{HeaderNames, StatusCode, Uri}
import sttp.shared.Identity
import sttp.tapir.server.netty.sync.{NettySyncServer, NettySyncServerOptions}
import sttp.tapir.server.stub.TapirStubInterpreter

import java.time.Instant
import java.nio.file.Path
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
    val maxUploadSize                                           = 1.mebibytes
    val date                                                    = Instant.parse("2026-01-01T00:00:00Z")
    val plantId                                                 = PlantId("p1")
    val photoUuid                                               = buildUuid(21)
    val photo                                                   = PlantPhoto(PhotoId(photoUuid), plantId, date)
    val jpegBytes                                               = Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)
    val pngBytes                                                = Array[Byte](0x89.toByte, 0x50, 0x4e, 0x47)
    val webpBytes                                               = Array[Byte](0x52, 0x49, 0x46, 0x46)
    val jpegUploadCall                                          = UploadCall(PhotoContent(ByteVector(jpegBytes), Jpeg), "upload-1")
    val pngUploadCall                                           = UploadCall(PhotoContent(ByteVector(pngBytes), Png), "png-upload")
    val jpgAliasUploadCall                                      = UploadCall(PhotoContent(ByteVector(jpegBytes), Jpeg), "jpg-alias-upload")
    val addedJson                                               = s"""{"id":"$photoUuid","capturedAt":"$date"}"""
    val observedUploads                                         = AtomicReference(Vector.empty[UploadCall])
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
    val photos = new PhotoManager:
      override def addPhoto(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult =
        observedUploads.updateAndGet(_ :+ UploadCall(content, idempotencyKey))
        addResultsByIdempotencyKey.getOrElse(idempotencyKey, sys.error(s"unexpected upload key: $idempotencyKey"))
      override def removePhoto(photo: PhotoId): RemovePhotoResult                          = sys.error("not exercised by upload scenarios")
      override def getPhotos(plant: PlantId, window: PhotoWindow): ListPhotosResult        = sys.error("not exercised by upload scenarios")
      override def getPhotoContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        sys.error("not exercised by upload scenarios")

    supervised:
      val binding =
        NettySyncServer(NettySyncServerOptions.customiseInterceptors.decodeFailureHandler(PhotoApi.decodeFailureHandler).options)
          .modifyConfig(_.noGracefulShutdown)
          .host("127.0.0.1")
          .port(0)
          .addEndpoints(PhotoApi.serverEndpoints(maxUploadSize)(using photos))
          .start()
      try
        val jpegResponse = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = "upload-1")(binding.port)
        assertEquals(jpegResponse.code -> decodeJsonBody(jpegResponse), StatusCode.Created -> parseJson(addedJson))
        assertEquals(observedUploads.get(), Vector(jpegUploadCall))

        val pngResponse             = uploadPhoto(plantId.value, pngBytes, contentType = "image/png", idempotencyKey = "png-upload")(binding.port)
        assertEquals(pngResponse.code -> decodeJsonBody(pngResponse), StatusCode.Created -> parseJson(addedJson))
        val expectedUploadsAfterPng = Vector(jpegUploadCall, pngUploadCall)
        assertEquals(observedUploads.get(), expectedUploadsAfterPng)

        val jpgAliasResponse = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpg", idempotencyKey = "jpg-alias-upload")(binding.port)
        assertEquals(jpgAliasResponse.code -> decodeJsonBody(jpgAliasResponse), StatusCode.Created -> parseJson(addedJson))
        val expectedUploadsAfterJpgAlias = Vector(jpegUploadCall, pngUploadCall, jpgAliasUploadCall)
        assertEquals(observedUploads.get(), expectedUploadsAfterJpgAlias)

        val webpResponse = uploadPhoto(plantId.value, webpBytes, contentType = "image/webp")(binding.port)
        assertEquals(webpResponse.code, StatusCode.UnsupportedMediaType)

        val bmpResponse         = uploadPhoto(plantId.value, bytes = Array[Byte](1, 2), contentType = "image/bmp")(binding.port)
        val expectedUnsupported =
          StatusCode.UnsupportedMediaType -> parseJson("""{"message":"unsupported media type: only image/jpeg and image/png are accepted"}""")
        assertEquals(bmpResponse.code -> decodeJsonBody(bmpResponse), expectedUnsupported)

        val oversized                  = Array.fill(maxUploadSize.toBytes.toInt + 1)(0.toByte)
        val uploadsBeforeOversizedFile = observedUploads.get()
        val oversizedResponse          = uploadPhoto(plantId.value, oversized, contentType = "image/jpeg")(binding.port)
        val expectedOversized          = StatusCode.PayloadTooLarge -> parseJson("""{"message":"photo exceeds the maximum upload size"}""")
        assertEquals(oversizedResponse.code -> decodeJsonBody(oversizedResponse), expectedOversized)
        assertEquals(observedUploads.get(), uploadsBeforeOversizedFile)

        val uploadsBeforeOversizedKey = observedUploads.get()
        val oversizedKey              = "a" * (2 * maxUploadSize.toBytes.toInt)
        val oversizedBody             = uploadPhoto(plantId.value, jpegBytes, contentType = "image/jpeg", idempotencyKey = oversizedKey)(binding.port)
        assertEquals(oversizedBody.code -> decodeJsonBody(oversizedBody), expectedOversized)
        assertEquals(observedUploads.get(), uploadsBeforeOversizedKey)

        val malformed = basicRequest.post(uri"http://127.0.0.1:${binding.port}/plants/${plantId.value}/photos")
          .multipartBody(multipart("idempotencyKey", "missing-file")).send(HttpClientSyncBackend())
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
      finally binding.stop()

  test("should list photos for a plant"):
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val plantId   = PlantId("p1")
    val photoUuid = buildUuid(21)
    val photo     = PlantPhoto(PhotoId(photoUuid), plantId, date)
    val pageJson  = s"""{"photos":[{"id":"$photoUuid","capturedAt":"$date"}],"hasNextPage":false}"""
    val refs      = Refs()
    val server    = buildPhotoApi(refs, getPhotosResult = ListPhotosResult.Read(PhotoPage(Vector(photo), hasNextPage = false)))

    val response = sendGetRequest(path = s"/plants/${plantId.value}/photos", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.Ok -> parseJson(pageJson))
    assertEquals(refs.requestedWindows.get(), Vector(PhotoWindow(offset = 0, size = 12)))

  test("should delete a photo"):
    val photoUuid = buildUuid(21)
    val photoId   = PhotoId(photoUuid)
    val plantId   = PlantId("p1")
    val date      = Instant.parse("2026-01-01T00:00:00Z")
    val photo     = PlantPhoto(photoId, plantId, date)
    val refs      = Refs()
    val server    = buildPhotoApi(refs, removePhotoResult = RemovePhotoResult.Removed(photo))

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code, StatusCode.NoContent)
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should return photo content with the correct Content-Type header"):
    val photoUuid   = buildUuid(21)
    val jpegBytes   = Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)
    val pngBytes    = Array[Byte](0x89.toByte, 0x50, 0x4e, 0x47)
    val jpegContent = PhotoContent(ByteVector(jpegBytes), Jpeg)
    val pngContent  = PhotoContent(ByteVector(pngBytes), Png)

    val refs       = Refs()
    val jpegServer = buildPhotoApi(refs, getContentResult = PhotoReadResult.Read(jpegContent))
    val pngServer  = buildPhotoApi(refs, getContentResult = PhotoReadResult.Read(pngContent))

    val jpegResponse = sendGetRequest(path = s"/photos/${photoUuid}/content", jpegServer)
    val pngResponse  = sendGetRequest(path = s"/photos/${photoUuid}/content", pngServer)

    assertEquals(jpegResponse.code, StatusCode.Ok)
    assertEquals(jpegResponse.header(HeaderNames.ContentType), "image/jpeg".some)
    assertEquals(pngResponse.header(HeaderNames.ContentType), "image/png".some)
    assertEquals(refs.requestedVariants.get(), Vector(PhotoVariant.Original, PhotoVariant.Original))

  test("should default to the original variant and accept both variants requested explicitly"):
    val photoUuid     = buildUuid(21)
    val jpegBytes     = Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)
    val refs          = Refs()
    val defaultServer = buildPhotoApi(refs, getContentResult = PhotoReadResult.Read(PhotoContent(ByteVector(jpegBytes), Jpeg)))

    val _ = sendGetRequest(path = s"/photos/${photoUuid}/content", defaultServer)
    val _ = sendGetRequest(path = s"/photos/${photoUuid}/content?variant=original", defaultServer)
    val _ = sendGetRequest(path = s"/photos/${photoUuid}/content?variant=thumbnail", defaultServer)

    assertEquals(refs.requestedVariants.get(), Vector(PhotoVariant.Original, PhotoVariant.Original, PhotoVariant.Thumbnail))

  test("should pass listing parameters to the photo manager"):
    val plantId = PlantId("p1")
    val refs    = Refs()
    val server  = buildPhotoApi(refs, getPhotosResult = ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)))

    val _ = sendGetRequest(path = s"/plants/${plantId.value}/photos?offset=5&pageSize=10", server)

    assertEquals(refs.requestedWindows.get(), Vector(PhotoWindow(offset = 5, size = 10)))

  test("should return 400 for invalid photo listing parameters"):
    val plantId = PlantId("p1")
    val refs    = Refs()
    val server  = buildPhotoApi(refs)

    val invalidOffsetStatus     = sendGetRequest(path = s"/plants/${plantId.value}/photos?offset=-1", server).code
    val zeroPageSizeStatus      = sendGetRequest(path = s"/plants/${plantId.value}/photos?pageSize=0", server).code
    val excessivePageSizeStatus = sendGetRequest(path = s"/plants/${plantId.value}/photos?pageSize=25", server).code

    assertEquals(invalidOffsetStatus, StatusCode.BadRequest)
    assertEquals(zeroPageSizeStatus, StatusCode.BadRequest)
    assertEquals(excessivePageSizeStatus, StatusCode.BadRequest)
    assertEquals(refs.requestedWindows.get(), Vector.empty)

  test("should reject malformed photo identifiers before calling the photo manager"):
    val refs   = Refs()
    val server = buildPhotoApi(refs)

    val deleteStatus  = sendDeleteRequest(path = "/photos/not-a-uuid", server).code
    val contentStatus = sendGetRequest(path = "/photos/not-a-uuid/content", server).code

    assertEquals(deleteStatus, StatusCode.BadRequest)
    assertEquals(contentStatus, StatusCode.BadRequest)
    assertEquals(refs.removedIds.get(), Vector.empty)
    assertEquals(refs.requestedVariants.get(), Vector.empty)

  test("should return 400 for an unrecognized variant"):
    val photoUuid = buildUuid(21)
    val refs      = Refs()
    val server    = buildPhotoApi(refs)

    val unrecognizedVariantStatus = sendGetRequest(path = s"/photos/${photoUuid}/content?variant=huge", server).code

    assertEquals(unrecognizedVariantStatus, StatusCode.BadRequest)
    assertEquals(refs.requestedVariants.get(), Vector.empty)

  test("should map a failed upload file read to the add failure"):
    val missing = Path.of("target", s"missing-upload-${UUID.randomUUID()}").toFile

    val readUploadResult = PhotoApi.readUpload(missing)

    assertEquals(readUploadResult, ApiError("photo could not be added").asLeft)

  test("should return 404 when removing an unknown photo"):
    val photoUuid = buildUuid(21)
    val photoId   = PhotoId(photoUuid)
    val refs      = Refs()
    val server    = buildPhotoApi(refs, removePhotoResult = RemovePhotoResult.PhotoMissing)

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"photo not found"}"""))
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should return 500 when photo removal fails"):
    val photoUuid         = buildUuid(21)
    val photoId           = PhotoId(photoUuid)
    val refs              = Refs()
    val server            = buildPhotoApi(refs, removePhotoResult = RemovePhotoResult.RemoveFailed(RuntimeException("store down")))
    val removeFailureBody = parseJson("""{"message":"photo could not be removed"}""")

    val response = sendDeleteRequest(path = s"/photos/${photoUuid}", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> removeFailureBody)
    assertEquals(refs.removedIds.get(), Vector(photoId))

  test("should return 500 when listing photos fails"):
    val plantId = PlantId("p1")
    val refs    = Refs()
    val server  = buildPhotoApi(refs, getPhotosResult = ListPhotosResult.ReadFailed(RuntimeException("store down")))

    val response = sendGetRequest(path = s"/plants/${plantId.value}/photos", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> parseJson("""{"message":"photos could not be read"}"""))
    assertEquals(refs.requestedWindows.get(), Vector(PhotoWindow(offset = 0, size = 12)))

  test("should return 404 when photo content is missing"):
    val photoUuid = buildUuid(21)
    val refs      = Refs()
    val server    = buildPhotoApi(refs, getContentResult = PhotoReadResult.ContentMissing)

    val response = sendGetRequest(path = s"/photos/${photoUuid}/content", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.NotFound -> parseJson("""{"message":"photo content not found"}"""))
    assertEquals(refs.requestedVariants.get(), Vector(PhotoVariant.Original))

  test("should return 500 when reading photo content fails"):
    val photoUuid       = buildUuid(21)
    val refs            = Refs()
    val server          = buildPhotoApi(refs, getContentResult = PhotoReadResult.ReadFailed(RuntimeException("store down")))
    val readFailureBody = parseJson("""{"message":"photo content could not be read"}""")

    val response = sendGetRequest(path = s"/photos/${photoUuid}/content", server)

    assertEquals(response.code -> decodeJsonBody(response), StatusCode.InternalServerError -> readFailureBody)
    assertEquals(refs.requestedVariants.get(), Vector(PhotoVariant.Original))

  final private case class Refs(
      removedIds: AtomicReference[Vector[PhotoId]] = AtomicReference(Vector.empty),
      requestedWindows: AtomicReference[Vector[PhotoWindow]] = AtomicReference(Vector.empty),
      requestedVariants: AtomicReference[Vector[PhotoVariant]] = AtomicReference(Vector.empty)
  )

  private case class UploadCall(content: PhotoContent, idempotencyKey: String)

  private def buildPhotoManagerStub(
      refs: Refs,
      removePhotoResult: RemovePhotoResult,
      getPhotosResult: ListPhotosResult,
      getContentResult: PhotoReadResult
  ) =
    new PhotoManager:
      override def addPhoto(plant: PlantId, content: PhotoContent, idempotencyKey: String): AddPhotoResult =
        sys.error("not exercised by stub scenarios")
      override def removePhoto(photo: PhotoId): RemovePhotoResult =
        refs.removedIds.updateAndGet(_ :+ photo).pipe(_ => removePhotoResult)
      override def getPhotos(plant: PlantId, window: PhotoWindow): ListPhotosResult =
        refs.requestedWindows.updateAndGet(_ :+ window).pipe(_ => getPhotosResult)
      override def getPhotoContent(photo: PhotoId, variant: PhotoVariant): PhotoReadResult =
        refs.requestedVariants.updateAndGet(_ :+ variant).pipe(_ => getContentResult)

  private def buildPhotoApi(
      refs: Refs,
      removePhotoResult: RemovePhotoResult = RemovePhotoResult.PhotoMissing,
      getPhotosResult: ListPhotosResult = ListPhotosResult.Read(PhotoPage(Vector.empty, hasNextPage = false)),
      getContentResult: PhotoReadResult = PhotoReadResult.ContentMissing
  ) =
    val photos = buildPhotoManagerStub(refs, removePhotoResult, getPhotosResult, getContentResult)
    TapirStubInterpreter(SttpBackendStub.synchronous)
      .whenServerEndpointsRunLogic(PhotoApi.serverEndpoints(1.mebibytes)(using photos))
      .backend()

  private type TestServer = SttpBackend[Identity, Any]

  private def uploadPhoto(plantId: String, bytes: Array[Byte], contentType: String, idempotencyKey: String = "idem-1")(port: Int) =
    basicRequest
      .post(uri"http://127.0.0.1:$port/plants/$plantId/photos")
      .multipartBody(multipart("file", bytes).contentType(contentType), multipart("idempotencyKey", idempotencyKey))
      .send(HttpClientSyncBackend())

  private def sendGetRequest(path: String, server: TestServer) =
    basicRequest.get(Uri.unsafeParse(s"http://test$path")).send(server)

  private def sendDeleteRequest(path: String, server: TestServer) =
    basicRequest.delete(Uri.unsafeParse(s"http://test$path")).send(server)

  private def decodeJsonBody(response: Response[Either[String, String]]) = parseJson(response.body.merge)
  private def parseJson(value: String)                                   = parse(value).fold(error => fail(error.message), identity)
