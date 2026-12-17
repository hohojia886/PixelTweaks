package io.github.hohojia886.pixeltweaks.core.ui

import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock

class ViewHierarchyUtilsTest {

    @Test
    fun testFindViewByPredicate() {
        val root = mock(ViewGroup::class.java)
        val child = mock(View::class.java)
        `when`(root.childCount).thenReturn(1)
        `when`(root.getChildAt(0)).thenReturn(child)
        `when`(child.tag).thenReturn("target_view")

        val found = ViewHierarchyUtils.findViewByPredicate(root) { it.tag == "target_view" }
        assertNotNull(found)
        assertEquals(child, found)

        assertNull(ViewHierarchyUtils.findViewByPredicate(root) { it.tag == "non_existent" })
    }

    @Test
    fun testFindViewsByClassName() {
        val root = mock(ViewGroup::class.java)
        val child1 = mock(View::class.java)
        val child2 = mock(View::class.java)
        `when`(root.childCount).thenReturn(2)
        `when`(root.getChildAt(0)).thenReturn(child1)
        `when`(root.getChildAt(1)).thenReturn(child2)

        assertEquals(3, ViewHierarchyUtils.findViewsByClassName(root, "View").size)
    }

    @Test
    fun testDumpViewHierarchy() {
        val root = mock(ViewGroup::class.java)
        val child = mock(View::class.java)
        `when`(root.childCount).thenReturn(1)
        `when`(root.getChildAt(0)).thenReturn(child)

        val dumpedLines = mutableListOf<String>()
        ViewHierarchyUtils.dumpViewHierarchy(root, 0) { dumpedLines.add(it) }
        assertEquals(2, dumpedLines.size)
    }
}
