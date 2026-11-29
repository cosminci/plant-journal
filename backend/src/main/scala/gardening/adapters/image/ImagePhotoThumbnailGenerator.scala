package gardening.adapters.image

import gardening.domain.plants.*
import gardening.ports.PhotoThumbnailGenerator
import gardening.ports.PhotoThumbnailGenerator.ThumbnailDerivationResult
import net.coobird.thumbnailator.Thumbnails
import scodec.bits.ByteVector
import squants.information.Information

import java.awt.Color
import java.awt.image.{BufferedImage, ImageObserver}
import java.io.{ByteArrayInputStream, ByteArrayOutputStream}
import scala.util.Try

object ImagePhotoThumbnailGenerator:

  def make(maxThumbnailSize: Information): PhotoThumbnailGenerator = LivePhotoThumbnailGenerator(maxThumbnailSize)

  final private case class Encoding(maxDimension: Int, quality: Float)

  private val ladder =
    Vector(Encoding(1024, 0.8f), Encoding(800, 0.8f), Encoding(800, 0.6f), Encoding(600, 0.6f), Encoding(600, 0.4f), Encoding(400, 0.4f))

  final private class LivePhotoThumbnailGenerator(maxThumbnailSize: Information) extends PhotoThumbnailGenerator:

    override def derive(original: PhotoContent): ThumbnailDerivationResult =
      Try:
        val upright  = Thumbnails.of(ByteArrayInputStream(original.bytes.toArray)).scale(1.0).useExifOrientation(true).asBufferedImage()
        val attempts = ladder.map(encodeJpeg(upright, _))
        val smallest =
          attempts.foldLeft(Array.emptyByteArray)((best, attempt) => if best.isEmpty || attempt.length < best.length then attempt else best)
        val chosen = attempts.find(_.length <= maxThumbnailSize.toBytes).getOrElse(smallest)
        PhotoContent(ByteVector(chosen), PhotoMediaType.Jpeg)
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
