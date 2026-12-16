package gardening.ports

import gardening.domain.plants.*

import PhotoContentStore.PhotoWriteResult
import PhotoContentStore.PhotoReadResult

trait PhotoContentStore:
  def store(photo: PhotoId, original: PhotoContent, thumbnail: PhotoContent): PhotoWriteResult
  def read(photo: PhotoId, variant: PhotoVariant): PhotoReadResult
  def delete(photo: PhotoId): PhotoWriteResult

object PhotoContentStore:

  enum PhotoWriteResult:
    case Written
    case WriteFailed(reason: Throwable)

  enum PhotoReadResult:
    case Read(content: PhotoContent)
    case ContentMissing
    case ReadFailed(reason: Throwable)
