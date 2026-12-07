// Test replacement for dictionary/utils/mmapped_buffer.cpp: instead of mmap() the file region is
// read into an exactly sized heap block so that AddressSanitizer sees out-of-bounds reads and writes
// on the dictionary buffer (memory from mmap is invisible to it). MAP_PRIVATE semantics are kept:
// writes (updatable mode) only change the in-memory copy.
// Behavior kept: size <= 0 or unreadable -> nullptr; empty file in the whole-file overload ->
// valid empty buffer. A region reaching past the end of the file returns nullptr.
#include "dictionary/utils/mmapped_buffer.h"

#include <cerrno>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

#include "dictionary/utils/file_utils.h"

namespace latinime {

/* static */ MmappedBuffer::MmappedBufferPtr MmappedBuffer::openBuffer(
        const char *const path, const int bufferOffset, const int bufferSize,
        const bool isUpdatable) {
    const int fd = open(path, O_RDONLY);
    if (fd < 0) return nullptr;
    if (bufferSize <= 0 || bufferOffset < 0) {
        close(fd);
        return nullptr;
    }
    uint8_t *const buf = static_cast<uint8_t *>(calloc(1, (size_t)bufferSize));
    int got = 0;
    while (got < bufferSize) {
        const ssize_t r = pread(fd, buf + got, bufferSize - got, (off_t)bufferOffset + got);
        if (r <= 0) break;
        got += (int)r;
    }
    if (got != bufferSize) {
        free(buf);
        close(fd);
        return nullptr;
    }
    return MmappedBufferPtr(new MmappedBuffer(buf, bufferSize, buf, bufferSize, fd, isUpdatable));
}

/* static */ MmappedBuffer::MmappedBufferPtr MmappedBuffer::openBuffer(
        const char *const path, const bool isUpdatable) {
    const int fileSize = FileUtils::getFileSize(path);
    if (fileSize == -1) {
        return nullptr;
    } else if (fileSize == 0) {
        return MmappedBufferPtr(new MmappedBuffer(isUpdatable));
    } else {
        return openBuffer(path, 0 /* bufferOffset */, fileSize, isUpdatable);
    }
}

/* static */ MmappedBuffer::MmappedBufferPtr MmappedBuffer::openBuffer(
        const char *const dirPath, const char *const fileName, const bool isUpdatable) {
    const int filePathBufferSize = PATH_MAX + 1;
    char filePath[filePathBufferSize];
    const int filePathLength = snprintf(filePath, filePathBufferSize, "%s%s", dirPath, fileName);
    if (filePathLength >= filePathBufferSize) {
        return nullptr;
    }
    return openBuffer(filePath, isUpdatable);
}

MmappedBuffer::~MmappedBuffer() {
    if (mAlignedSize == 0) {
        return;
    }
    free(mMmappedBuffer);
    close(mMmapFd);
}

}  // namespace latinime
