package gardening.adapters.file

import gardening.domain.plants.*
import gardening.ports.PhotoContentStore
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoContentStore.PhotoWriteResult
import scodec.bits.ByteVector

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.util.UUID

object FilePhotoContentStore:

  def make(directory: Path): PhotoContentStore = LiveFilePhotoContentStore(directory)

  final private class LiveFilePhotoContentStore(directory: Path) extends PhotoContentStore:

    override def store(id: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult =
      try
        Files.createDirectories(directory)
        publish(buildOriginalFilename(id, original.mediaType), original)
        publish(buildThumbnailFilename(id), thumbnail)
        PhotoWriteResult.Written
      catch case error: IOException => PhotoWriteResult.WriteFailed(error)

    private def publish(filename: String, content: PhotoContent) =
      val staged = directory.resolve(s"photo-${UUID.randomUUID}.pending")
      try
        val _ = Files.write(staged, content.bytes.toArray, CREATE_NEW)
        val _ = Files.move(staged, directory.resolve(filename), ATOMIC_MOVE, REPLACE_EXISTING)
      finally
        val _ = Files.deleteIfExists(staged)

    override def read(id: PhotoId, variant: PhotoVariant): PhotoReadResult =
      try
        variant match
          case PhotoVariant.Thumbnail =>
            val path = directory.resolve(buildThumbnailFilename(id))
            if !Files.exists(path) then PhotoReadResult.ContentMissing
            else PhotoReadResult.Read(PhotoContent(ByteVector(Files.readAllBytes(path)), PhotoMediaType.Jpeg))
          case PhotoVariant.Original =>
            PhotoMediaType.values.collectFirst:
              case mediaType if Files.exists(directory.resolve(buildOriginalFilename(id, mediaType))) => mediaType
            match
              case None            => PhotoReadResult.ContentMissing
              case Some(mediaType) =>
                val bytes = ByteVector(Files.readAllBytes(directory.resolve(buildOriginalFilename(id, mediaType))))
                PhotoReadResult.Read(PhotoContent(bytes, mediaType))
      catch case error: IOException => PhotoReadResult.ReadFailed(error)

    override def delete(id: PhotoId): PhotoWriteResult =
      try
        PhotoMediaType.values.foreach: mediaType =>
          val _ = Files.deleteIfExists(directory.resolve(buildOriginalFilename(id, mediaType)))
        val _ = Files.deleteIfExists(directory.resolve(buildThumbnailFilename(id)))
        PhotoWriteResult.Written
      catch case error: IOException => PhotoWriteResult.WriteFailed(error)

    private def buildOriginalFilename(id: PhotoId, mediaType: PhotoMediaType) =
      val extension = mediaType match
        case PhotoMediaType.Jpeg => "jpeg"
        case PhotoMediaType.Png  => "png"
      s"${id.value}-original.$extension"

    private def buildThumbnailFilename(id: PhotoId) = s"${id.value}-thumbnail.jpeg"
