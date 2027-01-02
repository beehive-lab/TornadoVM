/*
 * Copyright (c) 2026, APT Group, Department of Computer Science,
 * The University of Manchester.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */
package uk.ac.manchester.tornado.api.types.mapped;

/**
 * HAT's buffer declarations (openjdk/babylon {@code hat/}, code-reflection {@code 1792c001f45}), declared as
 * TornadoVM mapped types: the accessor methods and schema bodies are HAT's, with {@link MappedBuffer},
 * {@link MappedStruct} and {@link MappedUnion} in place of {@code Buffer}, {@code Struct} and {@code Union}.
 */
final class HatSchemas {

    private HatSchemas() {
    }

    /** hat.buffer.F32Array. */
    interface F32Array extends MappedBuffer {
        int length();

        float array(long idx);

        void array(long idx, float f);

        Schema<F32Array> schema = Schema.of(F32Array.class, a -> a.arrayLen("length").array("array"));
    }

    /** hat.buffer.F32ArrayPadded: a {@code long} pad keeps the array 16-byte aligned. */
    interface F32ArrayPadded extends MappedBuffer {
        long PAD_SIZE = 12;

        default int pad(int pad) {
            return pad;
        }

        int length();

        float array(long idx);

        void array(long idx, float f);

        Schema<F32ArrayPadded> schema = Schema.of(F32ArrayPadded.class, $ -> $.arrayLen("length").pad(PAD_SIZE).array("array"));
    }

    /** hat.buffer.S32Array2D, whose HAT schema is the code-model form {@code array(width() * height())}. */
    interface S32Array2D extends MappedBuffer {
        int width();

        int height();

        int array(long idx);

        void array(long idx, int i);

        default int get(int x, int y) {
            return array((long) y * width() + x);
        }

        Schema<S32Array2D> schema = Schema.of(S32Array2D.class, s -> s.arrayLen("width", "height").array("array"));
    }

    /** hat.buffer.S32RGBAImage. */
    interface S32RGBAImage extends MappedBuffer {
        int width();

        int height();

        int data(long idx);

        void data(long idx, int v);

        Schema<S32RGBAImage> schema = Schema.of(S32RGBAImage.class, s -> s.arrayLen("width", "height").stride(1).array("data"));
    }

    /** life.CellGrid. */
    interface CellGrid extends MappedBuffer {
        int width();

        int height();

        byte cell(long idx);

        void cell(long idx, byte b);

        Schema<CellGrid> schema = Schema.of(CellGrid.class, lifeData -> lifeData.arrayLen("width", "height").stride(2).array("cell"));
    }

    /** dft.Main.ComplexArray. */
    interface ComplexArray extends MappedBuffer {
        int length();

        interface Complex extends MappedStruct {
            float real();

            float imag();

            void real(float real);

            void imag(float imag);
        }

        Complex complex(long index);

        Schema<ComplexArray> schema = Schema.of(ComplexArray.class, complex -> complex.arrayLen("length").array("complex", array -> array.fields("real", "imag")));
    }

    /** violajones.ifaces.ResultTable: an atomic counter, then an array of structs. */
    interface ResultTable extends MappedBuffer {
        interface Result extends MappedStruct {
            float x();

            float y();

            float width();

            float height();

            void x(float x);

            void y(float y);

            void width(float width);

            void height(float height);
        }

        void atomicResultTableCount(int atomicResultTableCount);

        int atomicResultTableCount();

        int length();

        Result result(long idx);

        default int atomicResultTableCountInc() {
            int index = atomicResultTableCount();
            atomicResultTableCount(index + 1);
            return index;
        }

        Schema<ResultTable> schema = Schema.of(ResultTable.class, resultTable -> resultTable //
                .atomic("atomicResultTableCount") //
                .arrayLen("length").array("result", array -> array.fields("x", "y", "width", "height")));
    }

    /** violajones.ifaces.Cascade: three variable-length arrays, nested structs, a union, a fixed array of structs. */
    interface Cascade extends MappedBuffer {
        interface Feature extends MappedStruct {
            interface Rect extends MappedStruct {
                byte x();

                byte y();

                byte width();

                byte height();

                float weight();

                void x(byte x);

                void y(byte y);

                void width(byte width);

                void height(byte height);

                void weight(float height);
            }

            interface LinkOrValue extends MappedStruct {
                interface Anon extends MappedUnion {
                    int featureId();

                    float value();

                    void featureId(int featureId);

                    void value(float value);
                }

                boolean hasValue();

                void hasValue(boolean hasValue);

                Feature.LinkOrValue.Anon anon();
            }

            int id();

            float threshold();

            void id(int id);

            void threshold(float threshold);

            Feature.LinkOrValue left();

            Feature.LinkOrValue right();

            Feature.Rect rect(long idx);
        }

        interface Stage extends MappedStruct {
            int id();

            void id(int id);

            float threshold();

            short firstTreeId();

            short treeCount();

            void threshold(float threshold);

            void firstTreeId(short firstTreeId);

            void treeCount(short treeCount);
        }

        interface Tree extends MappedStruct {
            int id();

            void id(int id);

            void firstFeatureId(short firstFeatureId);

            void featureCount(short featureCount);

            short firstFeatureId();

            short featureCount();
        }

        int width();

        void width(int width);

        int height();

        void height(int height);

        int featureCount();

        Feature feature(long idx);

        int stageCount();

        Stage stage(long idx);

        int treeCount();

        Tree tree(long idx);

        Schema<Cascade> schema = Schema.of(Cascade.class, c -> c //
                .fields("width", "height") //
                .arrayLen("featureCount").array("feature", feature -> feature //
                        .fields("id", "threshold") //
                        .fields("left", "right", linkOrValue -> linkOrValue //
                                .field("hasValue") //
                                .pad(3) //
                                .field("anon", anon -> anon.fields("featureId", "value"))) //
                        .array("rect", 3, rect -> rect.fields("x", "y", "width", "height", "weight"))) //
                .arrayLen("stageCount").array("stage", stage -> stage.fields("id", "threshold", "firstTreeId", "treeCount")) //
                .arrayLen("treeCount").array("tree", tree -> tree.fields("id", "firstFeatureId", "featureCount")));
    }
}
