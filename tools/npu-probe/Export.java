// Export just the pinned network. The schema and builder come from the Android build cache.
import com.google.flatbuffers.FlatBufferBuilder;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.tensorflow.lite.schema.*;

class Export {
    private final FlatBufferBuilder fb = new FlatBufferBuilder(65536);
    private final List<Integer> tensors = new ArrayList<>();
    private final List<Integer> ops = new ArrayList<>();
    private final List<Integer> buffers = new ArrayList<>();

    private static int[] offsets(List<Integer> list) {
        return list.stream().mapToInt(Integer::intValue).toArray();
    }

    private int tensor(String name, int buffer, int... shape) {
        tensors.add(Tensor.createTensor(fb, Tensor.createShapeVector(fb, shape),
                TensorType.FLOAT32, buffer, fb.createString(name), 0, false, 0, 0));
        return tensors.size() - 1;
    }

    private int constant(String name, int... shape) throws IOException {
        int size = 4;
        for (int n : shape) size *= n;
        byte[] data = System.in.readNBytes(size);
        if (data.length != size) throw new IOException("Incomplete " + name);
        buffers.add(Buffer.createBuffer(fb, Buffer.createDataVector(fb, data)));
        return tensor(name, buffers.size() - 1, shape);
    }

    private void operation(int index, byte type, int options, int output, int... inputs) {
        ops.add(Operator.createOperator(fb, index, Operator.createInputsVector(fb, inputs),
                Operator.createOutputsVector(fb, new int[]{output}), type, options, 0, (byte) 0, 0, 0));
    }

    private int opcode(int code) {
        return OperatorCode.createOperatorCode(fb, (byte) code, 0, 1, code);
    }

    private byte[] build(int w, int h, String license) throws IOException {
        buffers.add(Buffer.createBuffer(fb, 0));
        int input = tensor("luma", 0, 1, h, w, 1);
        int prev = input, skip = -1;
        for (int i = 0; i < 7; i++) {
            if (i == 6) {
                int sum = tensor("sum", 0, 1, h, w, 16);
                operation(1, BuiltinOptions.AddOptions,
                        AddOptions.createAddOptions(fb, ActivationFunctionType.NONE, true), sum, prev, skip);
                prev = sum;
            }
            int channels = i == 6 ? 4 : 16;
            int kernel = constant("kernel" + i, channels, 3, 3, i == 0 ? 1 : 16);
            int bias = constant("bias" + i, channels);
            int next = tensor("conv" + i, 0, 1, h, w, channels);
            byte activation = i >= 1 && i <= 4 ? ActivationFunctionType.RELU : ActivationFunctionType.NONE;
            operation(0, BuiltinOptions.Conv2DOptions,
                    Conv2DOptions.createConv2DOptions(fb, Padding.SAME, 1, 1, activation, 1, 1),
                    next, prev, kernel, bias);
            prev = next;
            if (i == 0) skip = next;
        }
        if (System.in.read() != -1) throw new IOException("Unexpected weight data");
        int graph = SubGraph.createSubGraph(fb, SubGraph.createTensorsVector(fb, offsets(tensors)),
                SubGraph.createInputsVector(fb, new int[]{input}),
                SubGraph.createOutputsVector(fb, new int[]{prev}),
                SubGraph.createOperatorsVector(fb, offsets(ops)), fb.createString("main"));
        int[] codes = {opcode(BuiltinOperator.CONV_2D), opcode(BuiltinOperator.ADD)};
        int model = Model.createModel(fb, 3, Model.createOperatorCodesVector(fb, codes),
                Model.createSubgraphsVector(fb, new int[]{graph}), fb.createString(license),
                Model.createBuffersVector(fb, offsets(buffers)), 0, 0, 0);
        Model.finishModelBuffer(fb, model);
        return fb.sizedByteArray();
    }

    public static void main(String[] args) throws IOException {
        byte[] bytes = new Export().build(Integer.parseInt(args[0]), Integer.parseInt(args[1]), args[2]);
        ByteBuffer data = ByteBuffer.wrap(bytes);
        if (!Model.ModelBufferHasIdentifier(data) ||
                Model.getRootAsModel(data).subgraphs(0).operatorsLength() != 8) {
            throw new IOException("Bad TFLite graph");
        }
        Files.write(Path.of(args[3]), bytes);
    }
}
