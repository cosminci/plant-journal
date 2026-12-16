package gardening.adapters.file

import gardening.TestIds.buildUuid
import gardening.domain.plants.*
import gardening.domain.plants.PhotoMediaType.*
import gardening.ports.PhotoContentStore.PhotoReadResult
import gardening.ports.PhotoContentStore.PhotoWriteResult
import munit.FunSuite
import scodec.bits.ByteVector

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import scala.util.Using

class FilePhotoContentStoreSeamIntegrationTest extends FunSuite:

  private val photoId          = PhotoId(buildUuid(21))
  private val jpegContent      = PhotoContent(ByteVector(Array[Byte](0xff.toByte, 0xd8.toByte, 0x01)), Jpeg)
  private val pngContent       = PhotoContent(ByteVector(Array[Byte](0x89.toByte, 0x50, 0x4e, 0x47)), Png)
  private val thumbnailContent = PhotoContent(ByteVector(Array[Byte](0xff.toByte, 0xd8.toByte, 0x02)), Jpeg)

  test("should round-trip a jpeg original and its thumbnail"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.store(photoId, jpegContent, thumbnailContent), PhotoWriteResult.Written)

      assertEquals(photoFiles.read(photoId, PhotoVariant.Original), PhotoReadResult.Read(jpegContent))
      assertEquals(photoFiles.read(photoId, PhotoVariant.Thumbnail), PhotoReadResult.Read(thumbnailContent))
    finally deleteRecursively(dir)

  test("should round-trip a png original alongside its (always-jpeg) thumbnail"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.store(photoId, pngContent, thumbnailContent), PhotoWriteResult.Written)

      assertEquals(photoFiles.read(photoId, PhotoVariant.Original), PhotoReadResult.Read(pngContent))
      assertEquals(photoFiles.read(photoId, PhotoVariant.Thumbnail), PhotoReadResult.Read(thumbnailContent))
    finally deleteRecursively(dir)

  test("should publish photos with the same permissions as other files the process writes"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.store(photoId, jpegContent, thumbnailContent), PhotoWriteResult.Written)

      val published = Using.resource(Files.list(dir))(_.toList)
      val expected  = Files.getPosixFilePermissions(Files.write(dir.resolve("reference"), Array.emptyByteArray))
      assertEquals(published.size, 2)
      published.forEach(path => assertEquals(Files.getPosixFilePermissions(path), expected))
    finally deleteRecursively(dir)

  test("should return ContentMissing for an unknown photo id"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.read(photoId, PhotoVariant.Original), PhotoReadResult.ContentMissing)

      assertEquals(photoFiles.read(photoId, PhotoVariant.Thumbnail), PhotoReadResult.ContentMissing)
    finally deleteRecursively(dir)

  test("should delete both variants of an existing photo without error"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.store(photoId, jpegContent, thumbnailContent), PhotoWriteResult.Written)

      assertEquals(photoFiles.delete(photoId), PhotoWriteResult.Written)
      assertEquals(photoFiles.read(photoId, PhotoVariant.Original), PhotoReadResult.ContentMissing)
      assertEquals(photoFiles.read(photoId, PhotoVariant.Thumbnail), PhotoReadResult.ContentMissing)
    finally deleteRecursively(dir)

  test("should return Written when deleting a nonexistent photo"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)

      assertEquals(photoFiles.delete(photoId), PhotoWriteResult.Written)
    finally deleteRecursively(dir)

  test("should create missing parent directories on store"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val nested     = dir.resolve("a").resolve("b").resolve("c")
      val photoFiles = FilePhotoContentStore.make(nested)

      assertEquals(photoFiles.store(photoId, jpegContent, thumbnailContent), PhotoWriteResult.Written)

      assertEquals(photoFiles.read(photoId, PhotoVariant.Original), PhotoReadResult.Read(jpegContent))
    finally deleteRecursively(dir)

  test("should return WriteFailed when the directory path is a file"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val file       = dir.resolve("not-a-dir")
      val _          = Files.write(file, Array[Byte](1, 2, 3))
      val photoFiles = FilePhotoContentStore.make(file)

      photoFiles.store(photoId, jpegContent, thumbnailContent) match
        case PhotoWriteResult.WriteFailed(_: IOException) => ()
        case other                                        => fail(s"expected WriteFailed with IOException, got $other")
    finally deleteRecursively(dir)

  test("should return ReadFailed when a found file cannot be read"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)
      // A directory at the expected path is unreadable as bytes regardless of file permissions or
      // user privilege (unlike a chmod-based fault, which root ignores), so this deterministically
      // exercises the IOException branch under any user, including CI's root.
      Files.createDirectory(dir.resolve(s"${photoId.value}-original.jpeg"))

      photoFiles.read(photoId, PhotoVariant.Original) match
        case PhotoReadResult.ReadFailed(_: IOException) => ()
        case other                                      => fail(s"expected ReadFailed, got $other")
    finally deleteRecursively(dir)

  test("should return WriteFailed when an existing photo cannot be deleted"):
    val dir = Files.createTempDirectory("gardening-test-photos-")
    try
      val photoFiles = FilePhotoContentStore.make(dir)
      val photoDir   = dir.resolve(s"${photoId.value}-original.jpeg")
      // A non-empty directory at the expected path can never be deleted via deleteIfExists
      // (DirectoryNotEmptyException, an IOException), regardless of user privilege.
      Files.createDirectory(photoDir)
      val _ = Files.write(photoDir.resolve("child"), Array[Byte](1))

      photoFiles.delete(photoId) match
        case PhotoWriteResult.WriteFailed(_: IOException) => ()
        case other                                        => fail(s"expected WriteFailed, got $other")
    finally deleteRecursively(dir)

  private def deleteRecursively(path: Path): Unit =
    if Files.isDirectory(path) then
      Using.resource(Files.list(path))(_.forEach(deleteRecursively))
    val _ = Files.deleteIfExists(path)
