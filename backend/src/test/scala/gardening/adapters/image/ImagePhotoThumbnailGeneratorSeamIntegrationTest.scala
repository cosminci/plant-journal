package gardening.adapters.image

import gardening.domain.plants.*
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import munit.FunSuite
import scodec.bits.ByteVector
import squants.information.InformationConversions.*

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import javax.imageio.ImageIO
import scala.util.Using
import scala.util.chaining.scalaUtilChainingOps

class ImagePhotoThumbnailGeneratorSeamIntegrationTest extends FunSuite:

  private val originalsForSizeCheck = Seq(
    "a small solid PNG"  -> (() => encode(buildSolidImage(width = 300, height = 200, color = Color.BLUE), format = "png")),
    "a large noisy JPEG" -> (() => encode(buildNoisyImage(width = 2000, height = 1500), format = "jpg"))
  )

  for (description, buildOriginal) <- originalsForSizeCheck do
    test(s"should derive a JPEG thumbnail within the configured size from $description"):
      val maxThumbnailSize = 100.kibibytes
      val generator        = ImagePhotoThumbnailGenerator.make(maxThumbnailSize)
      val original         = buildOriginal()

      val result = generator.derive(original)

      result match
        case ThumbnailDerivationResult.Derived(thumbnail) =>
          val actualBytes = thumbnail.bytes.length
          assertEquals(thumbnail.mediaType, PhotoMediaType.Jpeg)
          val maxBytes = maxThumbnailSize.toBytes
          assert(actualBytes <= maxBytes, s"expected <= $maxBytes bytes, got $actualBytes bytes")
        case ThumbnailDerivationResult.DerivationFailed(reason) => fail(s"expected a derived thumbnail, got $reason")

  test("should keep the dimensions of a small original"):
    val generator = ImagePhotoThumbnailGenerator.make(maxThumbnailSize = 100.kibibytes)
    val image     = buildSolidImage(width = 300, height = 200, color = Color.BLUE)
    val original  = encode(image, format = "png")

    val result = generator.derive(original)

    result match
      case ThumbnailDerivationResult.Derived(thumbnail) =>
        val decoded = ImageIO.read(ByteArrayInputStream(thumbnail.bytes.toArray))
        assertEquals(decoded.getWidth, 300)
        assertEquals(decoded.getHeight, 200)
      case ThumbnailDerivationResult.DerivationFailed(reason) => fail(s"expected a derived thumbnail, got $reason")

  test("should flatten a transparent original onto an opaque background"):
    val generator = ImagePhotoThumbnailGenerator.make(maxThumbnailSize = 100.kibibytes)
    val image     = BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB).tap { image =>
      val graphics = image.createGraphics()
      graphics.setColor(Color(0, 0, 0, 0))
      graphics.fillRect(0, 0, 4, 4)
      graphics.dispose()
    }
    val original = encode(image, format = "png")

    val result = generator.derive(original)

    result match
      case ThumbnailDerivationResult.Derived(thumbnail) =>
        val decoded = ImageIO.read(ByteArrayInputStream(thumbnail.bytes.toArray))
        assertEquals(decoded.getRGB(0, 0) & 0x00ffffff, 0x00ffffff)
      case ThumbnailDerivationResult.DerivationFailed(reason) => fail(s"expected a derived thumbnail, got $reason")

  test("should orient the thumbnail to match how a browser renders the original, not how the camera stored it"):
    val generator = ImagePhotoThumbnailGenerator.make(maxThumbnailSize = 100.kibibytes)
    val path      = "/gardening/usecases/rozmarin-orientation-6.jpg"
    val stream    = Option(getClass.getResourceAsStream(path)).getOrElse(fail(s"missing image fixture $path"))
    val bytes     = Using.resource(stream)(_.readAllBytes())
    val original  = PhotoContent(ByteVector(bytes), PhotoMediaType.Jpeg)

    val result = generator.derive(original)

    result match
      case ThumbnailDerivationResult.Derived(thumbnail) =>
        val decoded = ImageIO.read(ByteArrayInputStream(thumbnail.bytes.toArray))
        assert(decoded.getWidth < decoded.getHeight, s"expected a portrait thumbnail, got ${decoded.getWidth}x${decoded.getHeight}")
      case ThumbnailDerivationResult.DerivationFailed(reason) => fail(s"expected a derived thumbnail, got $reason")

  test("should fail to derive a thumbnail from content that isn't a decodable image"):
    val generator = ImagePhotoThumbnailGenerator.make(maxThumbnailSize = 100.kibibytes)
    val malformed = PhotoContent(ByteVector(Array[Byte](1, 2, 3)), PhotoMediaType.Jpeg)

    val result = generator.derive(malformed)

    result match
      case _: ThumbnailDerivationResult.DerivationFailed => ()
      case _: ThumbnailDerivationResult.Derived          => fail("expected derivation to fail for undecodable content")

  private def buildSolidImage(width: Int, height: Int, color: Color): BufferedImage =
    BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).tap { image =>
      val graphics = image.createGraphics()
      graphics.setColor(color)
      graphics.fillRect(0, 0, width, height)
      graphics.dispose()
    }

  private def buildNoisyImage(width: Int, height: Int): BufferedImage =
    BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).tap { image =>
      val random = Random(42)
      for
        x <- 0 until width
        y <- 0 until height
      do image.setRGB(x, y, random.nextInt())
    }

  private def encode(image: BufferedImage, format: String): PhotoContent =
    val output    = ByteArrayOutputStream()
    val _         = ImageIO.write(image, format, output)
    val mediaType = format match
      case "png" => PhotoMediaType.Png
      case _     => PhotoMediaType.Jpeg
    PhotoContent(ByteVector(output.toByteArray), mediaType)
