package com.loakraken.refining.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Random;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** 가진 수에서 자른 합성곱(#799)이 자르지 않은 합성곱과 같은 부족분을 준다. */
class OwnedPlanSearchTest {
  @Test
  void 자른_합성곱으로_센_부족분은_자르지_않고_센_값과_같다() {
    var random = new Random(799);
    for (int trial = 0; trial < 500; trial++) {
      var dists = new ArrayList<double[]>();
      double mean = 0;
      for (int k = 0, n = 1 + random.nextInt(5); k < n; k++) {
        var d = new double[1 + random.nextInt(8)];
        double sum = 0;
        for (int x = 0; x < d.length; x++) sum += d[x] = random.nextDouble();
        for (int x = 0; x < d.length; x++) {
          d[x] /= sum;
          mean += x * d[x];
        }
        dists.add(d);
      }
      double[] full = {1};
      for (var d : dists) full = full(full, d);
      long have = random.nextInt(full.length + 3);
      double expected = 0;
      for (int x = 0; x < full.length; x++) expected += Math.max(0, x - have) * full[x];
      assertThat(OwnedPlanSearch.shortfall(dists, mean, have))
          .as("trial %d have %d", trial, have)
          .isCloseTo(expected, Offset.offset(1e-9));
    }
  }

  private static double[] full(double[] a, double[] b) {
    var out = new double[a.length + b.length - 1];
    for (int i = 0; i < a.length; i++) for (int j = 0; j < b.length; j++) out[i + j] += a[i] * b[j];
    return out;
  }
}
