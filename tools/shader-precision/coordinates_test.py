#!/usr/bin/env python3
"""Checks that coordinates.py finds reduced precision in front of a threshold, and only there."""
import unittest

from coordinates import disassemble, inspect

SHADER = """#version 310 es
precision highp float;
precision highp int;
layout(local_size_x = 1) in;
layout(binding = 0) uniform highp sampler2D tex;
layout(rgba16f, binding = 0) writeonly uniform highp image2D out_image;
%s
void main() {
    ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
    float exact = texelFetch(tex, pos, 0).r;
    mediump float f = texelFetch(tex, pos, 0).r;
    mediump vec4 sum = vec4(0.0);
    sum += vec4(0.25) * f;
    sum += vec4(0.25) * f;
    vec4 result = vec4(0.0);
    %s
    imageStore(out_image, pos, result);
}
"""


def relaxed(body, functions=""):
    return inspect(disassemble(SHADER % (functions, body)))[1]


class ConditionsTest(unittest.TestCase):

    def test_a_threshold_is_found(self):
        for body in (
            "result = sum.x > 0.50001 ? vec4(1.0) : vec4(0.0);",
            "result = mix(vec4(0.0), vec4(1.0), greaterThan(sum, vec4(0.50001)));",
            "if (sum.x > 0.50001) result = vec4(1.0);",
            "if (exact > 0.1 && sum.x > 0.50001) result = vec4(1.0);",
            "bool bright = exact > 0.1 || sum.x > 0.50001; result = bright ? vec4(1.0) : vec4(0.0);",
            "float copy = sum.x; result = copy * 2.0 > 1.00002 ? vec4(1.0) : vec4(0.0);",
            "for (int i = 0; i < 4 && sum.x > 0.50001; i++) result += vec4(0.1);",
            "switch (int(sum.x * 4.0)) { case 2: result = vec4(1.0); }",
            "result = step(vec4(0.50001), sum);",
            "result = sign(sum - 0.50001);",
            "result = floor(sum + 0.49999);",
            "result = vec4(float(int(sum.x + 0.49999)));",
        ):
            with self.subTest(body):
                self.assertTrue(relaxed(body))

    def test_a_threshold_behind_a_function_is_found(self):
        self.assertTrue(relaxed(
            "result = light(sum) > 0.50001 ? vec4(1.0) : vec4(0.0);", "float light(vec4 c) { return c.x; }"))
        self.assertTrue(relaxed(
            "float l; light(sum, l); if (l > 0.50001) result = vec4(1.0);", "void light(vec4 c, out float l) { l = c.x; }"))

    def test_a_coordinate_is_found(self):
        self.assertTrue(relaxed("result = texture(tex, sum.xy);"))

    def test_the_branches_may_be_reduced(self):
        for body in (
            "result = sum;",
            "result = exact > 0.50001 ? sum : vec4(0.0);",
            "if (exact > 0.50001) result = sum * 2.0;",
            "result = max(sum, vec4(0.0));",
        ):
            with self.subTest(body):
                self.assertEqual(relaxed(body), [])


if __name__ == "__main__":
    unittest.main()
