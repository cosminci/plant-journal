package gardening.ports

import PhotoContentStore.{PhotoWriteResult, PhotoReadResult}
import gardening.domain.plants.*

trait PhotoContentStore:
  def put(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult
  def get(photo: PhotoId, variant: PhotoVariant): PhotoReadResult
  def delete(photo: PhotoId): PhotoWriteResult

object PhotoContentStore:

  enum PhotoWriteResult:
    case Written
    case WriteFailed(reason: Throwable)

  enum PhotoReadResult:
    case Read(content: PhotoContent)
    case ContentMissing
    case ReadFailed(reason: Throwable)
