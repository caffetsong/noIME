// Part of t9_test (test/*_test.cc is globbed into one gtest binary, so this file has no main of its own:
// a second main stopped t9_test from linking, and with it the native step of scripts/p0_gate.py).
#include <gtest/gtest.h>
#include "../src/exact_letter_mask.h"

TEST(ExactLetterMask, AliasInsertLookupAfterEditSegment) {
  using namespace cyime::exact_letter;
  EXPECT_TRUE(Alias("w!r%", 'w') == '!');
  EXPECT_TRUE(Alias("w!r%", 'r') == '%');
  EXPECT_FALSE(Alias("w!r%", 'e'));
  EXPECT_FALSE(Alias("w!r", 'w'));
  EXPECT_TRUE(Insert("", "U26", 3, 'w', 0).empty());  // Old, unmodified schema.

  const auto first = Insert("", "", 0, 'w', '!');
  EXPECT_TRUE(Lookup(first, "w") == "!");
  EXPECT_TRUE(Lookup(first, "e") == "e");  // A stale selection cannot affect other input.
  const auto both = Insert(first, "w", 1, 'r', '%');
  EXPECT_TRUE(Lookup(both, "wr") == "!%");
  const auto shifted = AfterEdit(both, "wUr", 2);
  EXPECT_TRUE(Lookup(shifted, "wUr") == "!U%");
  EXPECT_TRUE(AfterEdit(shifted, "wr", 1) == both);
  EXPECT_TRUE(AfterEdit(both, "w", 1) == first);
  EXPECT_TRUE(AfterEdit(first, "", 0).empty());
  EXPECT_TRUE(AfterEdit("", "w", 1).empty());  // Clear and retype.

  const auto second = Insert("", "w", 1, 'w', '!');
  EXPECT_TRUE(Lookup(second, "ww") == "w!");
  EXPECT_TRUE(AfterEdit(second, "w", 0) == first);
  EXPECT_TRUE(AfterEdit(second, "w", 1).empty());
  EXPECT_TRUE(AfterEdit(second, "we", 2).empty());
  const auto suffix = AfterEdit(second, "ww'an", 5);
  EXPECT_TRUE(Segment(suffix, "ww'an", 1, "w'an") == "!'an");
  EXPECT_TRUE(Segment(suffix, "ww'an", 0, "w").empty());
  EXPECT_TRUE(Segment(suffix, "ww'an", 1, "e").empty());
  EXPECT_TRUE(Segment(suffix, "ww'an", 1, "w") == "!");
  EXPECT_TRUE(AfterEdit(suffix, "w", 1).empty());
}
