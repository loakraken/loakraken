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

  @Test
  void 가진_수에서_미리_자른_묶음을_넣어도_부족분은_같다() {
    // 팔 보호구 분포는 요청마다 한 번 가진 수에서 잘라 둔다(≥가진 수는 한 칸). 길이로 센 최댓값이 가진 수와 같아도 0으로 끊으면 안 된다.
    var random = new Random(1493);
    int checked = 0;
    for (int trial = 0; trial < 500; trial++) {
      var fixed = new ArrayList<double[]>();
      var searched = new ArrayList<double[]>();
      double mean = 0;
      for (int k = 0, n = 1 + random.nextInt(4); k < n; k++) {
        var d = new double[2 + random.nextInt(8)];
        double sum = 0;
        for (int x = 0; x < d.length; x++) sum += d[x] = random.nextDouble();
        for (int x = 0; x < d.length; x++) {
          d[x] /= sum;
          mean += x * d[x];
        }
        (k == 0 || random.nextBoolean() ? fixed : searched).add(d);
      }
      double[] full = {1};
      for (var d : fixed) full = full(full, d);
      for (var d : searched) full = full(full, d);
      long have = 1 + random.nextInt(full.length + 2);
      double[] folded = {1};
      for (var d : fixed) folded = OwnedPlanSearch.convolve(folded, d, (int) have);
      var dists = new ArrayList<double[]>();
      dists.add(folded);
      dists.addAll(searched);
      double expected = 0;
      for (int x = 0; x < full.length; x++) expected += Math.max(0, x - have) * full[x];
      if (searched.isEmpty() && folded.length - 1 == have && expected > 0) checked++;
      assertThat(OwnedPlanSearch.shortfall(dists, mean, have))
          .as("trial %d have %d", trial, have)
          .isCloseTo(expected, Offset.offset(1e-9));
    }
    assertThat(checked).as("묶음 하나가 가진 수에서 잘린 경우").isPositive();
  }

  private static double[] full(double[] a, double[] b) {
    var out = new double[a.length + b.length - 1];
    for (int i = 0; i < a.length; i++) for (int j = 0; j < b.length; j++) out[i + j] += a[i] * b[j];
    return out;
  }
}
