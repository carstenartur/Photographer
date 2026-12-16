"""Generated controls for reference-depth statistics; never download photographs."""
from array import array
import unittest

from analyze_focus_planes import Samples, errors, fit_lookup, label, ranks, spearman


def samples(scene, depth, plane):
    return Samples(scene, "test", array("I", range(len(depth))), array("f", depth), array("f", plane),
                   array("f", [1] * len(depth)), bytearray(len(depth)))


class FocusPlaneAnalysisTest(unittest.TestCase):
    def test_signed_rank_and_ties_are_not_optimistically_reordered(self):
        self.assertEqual([.5, .5, 2], ranks([1, 1, 8]))
        self.assertAlmostEqual(1, spearman([1, 1, 3], [2, 2, 7]))
        self.assertAlmostEqual(-1, spearman([1, 1, 3], [7, 7, 2]))
        self.assertIsNone(spearman([1, 1], [1, 2]))
        self.assertIsNone(spearman([float("nan"), 1], [2, 3]))

    def test_held_out_truth_cannot_change_training_lookup(self):
        train = samples("train", [.25, .75], [1, 2])
        test = samples("test", [2, 3], [1, 2])
        fit = fit_lookup([train, test], "test", 3)
        test.depth = array("f", [30, 40])
        changed = fit_lookup([train, test], "test", 3)
        self.assertEqual(fit, changed)
        self.assertEqual([.5, .25, .75, .5], fit[0])
        self.assertEqual(.5, fit[1])
        self.assertEqual([0, 1, 1, 0], fit[2])

    def test_missing_training_category_uses_only_training_mean(self):
        fit = fit_lookup([samples("train", [1, 3], [1, 1]), samples("test", [.1], [2])], "test", 2)
        self.assertEqual(2, fit[0][2])
        self.assertEqual(2, fit[1])
        self.assertEqual(0, fit[2][2])
        self.assertIsNone(fit_lookup([samples("test", [2], [1])], "test", 2))

    def test_empty_validity_mask_has_no_zero_error_claim(self):
        self.assertEqual((None, None), errors([1], [9], [False]))
        self.assertEqual((2, 2), errors([1, 3], [3, 1]))
        with self.assertRaises(ValueError):
            errors([1, 3], [1])

    def test_category_rounding_matches_java(self):
        self.assertEqual(1, label(1.49))
        self.assertEqual(2, label(1.5))
        self.assertEqual(3, label(2.5))


if __name__ == "__main__":
    unittest.main()
