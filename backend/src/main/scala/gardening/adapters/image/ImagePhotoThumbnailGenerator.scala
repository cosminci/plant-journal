package gardening.adapters.image

import gardening.domain.plants.*
import gardening.ports.PhotoThumbnailGenerator
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import net.coobird.thumbnailator.Thumbnails
import scodec.bits.ByteVector
import squants.information.Information

import java.awt.Color
import java.awt.image.BufferedImage
import java.awt.image.ImageObserver
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import scala.util.Try

object ImagePhotoThumbnailGenerator:

  def make(maxThumbnailSize: Information): PhotoThumbnailGenerator = LiveImagePhotoThumbnailGenerator(maxThumbnailSize)

  final private case class Encoding(maxDimension: Int, quality: Float)

  private val preferredEncodings =
    Vector(Encoding(1024, 0.8f), Encoding(800, 0.8f), Encoding(800, 0.6f), Encoding(600, 0.6f), Encoding(600, 0.4f), Encoding(400, 0.4f))

  final private class LiveImagePhotoThumbnailGenerator(maxThumbnailSize: Information) extends PhotoThumbnailGenerator:

    override def derive(original: PhotoContent): ThumbnailDerivationResult =
      Try:
        val orientedImage = Thumbnails.of(ByteArrayInputStream(original.bytes.toArray)).scale(1.0).useExifOrientation(true).asBufferedImage()
        val encodedImages = preferredEncodings.map(encodeJpeg(orientedImage, _))
        val smallestImage =
          encodedImages.foldLeft(Array.emptyByteArray): (smallest, encodedImage) =>
            if smallest.isEmpty || encodedImage.length < smallest.length then encodedImage else smallest
        val thumbnailBytes = encodedImages.find(_.length <= maxThumbnailSize.toBytes).getOrElse(smallestImage)
        PhotoContent(ByteVector(thumbnailBytes), PhotoMediaType.Jpeg)
      .fold(ThumbnailDerivationResult.DerivationFailed.apply, ThumbnailDerivationResult.Derived.apply)

    // $COVERAGE-OFF$
    private val noopObserver: ImageObserver = (_, _, _, _, _, _) => true
    // $COVERAGE-ON$

    private def encodeJpeg(source: BufferedImage, encoding: Encoding) =
      val opaque   = BufferedImage(source.getWidth, source.getHeight, BufferedImage.TYPE_INT_RGB)
      val graphics = opaque.createGraphics()
      try
        graphics.setColor(Color.WHITE)
        graphics.fillRect(0, 0, source.getWidth, source.getHeight)
        graphics.drawImage(source, 0, 0, noopObserver)
      finally graphics.dispose()

      val scale  = 1.0.min(encoding.maxDimension.toDouble / source.getWidth.max(source.getHeight))
      val output = ByteArrayOutputStream()
      Thumbnails.of(opaque).scale(scale).outputFormat("jpg").outputQuality(encoding.quality).toOutputStream(output)
      output.toByteArray
