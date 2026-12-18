package com.johun.fst

import com.johun.fst.engine.ModelCatalog
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 허깅페이스 모델 직접 추가 */
class ModelsTest {
    @Test fun customEntryFromRepoFiles() {
        val m = ModelCatalog.customEntry("https://huggingface.co/Org/Some-VL-GGUF/",
            ModelCatalog.HfFile("sub/Some-Q4_K_M.gguf", 1_000, "aa"), ModelCatalog.HfFile("mmproj-F16.gguf", 500, "bb"), "apache-2.0")
        assertTrue(m.id.startsWith("custom-"))
        assertEquals("https://huggingface.co/Org/Some-VL-GGUF/resolve/main/sub/Some-Q4_K_M.gguf", m.files[0].url)
        assertEquals("Some-Q4_K_M.gguf", m.files[0].file)     // 저장 파일 이름은 경로 마지막 부분
        assertEquals("mmproj-F16.gguf", m.files[1].file)
        assertEquals(1_500, m.totalBytes)
        assertEquals(m, ModelCatalog.fromJson(JSONObject(ModelCatalog.toJson(m).toString()))) // 저장·불러오기
        assertTrue(ModelCatalog.customEntry("a/b", ModelCatalog.HfFile("x.gguf", 1, ""), ModelCatalog.HfFile("y.gguf", 1, ""), "cc-by-nc-4.0").nonCommercial)
    }
}
