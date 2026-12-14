package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.*

class ChapterPageBindingTest {
    private val page="https://example.invalid/a.jpg?version=1"
    private val key=ChapterPageBinding.selection("title","chapter",2,page,8)

    @Test fun ordinalAndUrlAreBothPartOfTheSelection(){
        assertNotEquals(key,ChapterPageBinding.selection("title","chapter",1,page,8))
        assertNotEquals(key,ChapterPageBinding.selection("title","chapter",2,page,9))
        assertNotEquals(key,ChapterPageBinding.selection("title","chapter",2,page+"2",8))
        assertNotEquals(key,ChapterPageBinding.selection("title","other",2,page,8))
        assertNotEquals(key,ChapterPageBinding.selection("other","chapter",2,page,8))
    }
    @Test fun aChangedPageCannotBeReboundAndAValidatedArchiveCanRestoreIt(){
        val dir=Files.createTempDirectory("comic-page").toFile()
        try{
            val target=File(dir,"one.image")
            val original=ByteArray(8192){(it*19).toByte()}
            target.writeBytes(original)
            val record=ChapterPageBinding(key,"page.jpg",target.length(),
                ChapterPageBinding.sha256(target){false},"\"revision-one\"")
            val receipt=File(dir,"one.page")
            record.save(receipt)
            assertEquals(record,ChapterPageBinding.read(receipt,key))
            assertNull(ChapterPageBinding.read(receipt,"different"))
            assertTrue(record.materialize(target,null){false})
            target.writeBytes(original.copyOf().apply{this[0]=3})
            assertFalse(record.materialize(target,null){false})
            val cbz=File(dir,"previous.cbz")
            ZipOutputStream(cbz.outputStream()).use{
                it.putNextEntry(ZipEntry(record.entry))
                it.write(original)
                it.closeEntry()
            }
            ZipFile(cbz).use{
                assertTrue(record.materialize(target,it){false})
            }
            assertArrayEquals(original,target.readBytes())
            record.copy(strongTag="W/\"unsafe\"").save(receipt)
            assertNull(ChapterPageBinding.read(receipt,key))
        }finally{dir.deleteRecursively()}
    }
}
