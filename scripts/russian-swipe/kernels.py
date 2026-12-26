"""Small-alphabet CTC, packed adjacent repeats. One Metal SIMD group per gesture."""

import mlx.core as mx
import numpy as np

forward = mx.fast.metal_kernel(
    name="align_swipe",
    input_names=["input_lp", "words"],
    output_names=["loss", "posterior"],
    source=r"""
    const uint index=thread_position_in_grid.x;
    const uint row=index/32;
    const ushort lane=index%32;
    const int size=words[row*16];
    const int last=size*2;
    const bool live=lane<=last;
    const bool blank=(lane&1)==0;
    const int id=blank? 0 : (lane+1)/2;
    const float small=-1.e28f;
    float alpha[Steps];
    float val=lane==0 ? 0.f:small;
    for(int t=0;t<Steps;t++) {
        const float k=metal::simd_shuffle_up(val,ushort(1));
        const float j=metal::simd_shuffle_up(val,ushort(2));
        float a=lane>0?k:small;
        float b=!blank && lane>=3?j:small;
        float m=metal::max(val,metal::max(a,b));
        float u=metal::fast::log(metal::fast::exp(a-m)+metal::fast::exp(b-m)+metal::fast::exp(val-m));
        val=live ? m+u+input_lp[(row*Steps+t)*16+id] : small;
        alpha[t]=val;
    }
    const float l1=metal::simd_shuffle(val,ushort(last));
    const float l2=metal::simd_shuffle(val,ushort(metal::max(0,last-1)));
    float m=metal::max(l1,l2);
    float norm=m+metal::fast::log(metal::fast::exp(l1-m)+metal::fast::exp(l2-m));
    if(lane==0)loss[row]=-norm;
    val=live&&lane+1>=last?0.f:small;
    for(int t=Steps-1;t>=0;t--){
        float post=live?metal::fast::exp(alpha[t]+val-norm):0.f;
        float total=metal::simd_sum(blank?post:0.f);
        if(lane==0)posterior[(row*Steps+t)*16]=total;
        else if(!blank&&lane<31)posterior[(row*Steps+t)*16+id]=post;
        val+=live?input_lp[(row*Steps+t)*16+id]:0.f;
        float a=metal::simd_shuffle_down(val,ushort(1));
        float b=metal::simd_shuffle_down(val,ushort(2));
        if(lane>=last)a=small;
        if(lane+2>last || blank)b=small;
        float p=metal::max(val,metal::max(a,b));
        float u=metal::fast::log(metal::fast::exp(a-p)+metal::fast::exp(b-p)+metal::fast::exp(val-p));
        val=live?p+u:small;
    }
    """,
)


def ctc(out, words):
    size, steps, _ = out.shape
    fl = out.astype(mx.float32)
    log_probs = fl - mx.logsumexp(fl, axis=-1, keepdims=True)
    ids = mx.concatenate((mx.zeros((size, 1), mx.int32), words[:, 1:].astype(mx.int32)), axis=1)
    lp = mx.take_along_axis(log_probs, ids[:, None, :], axis=2)
    losses, weight = forward(
        inputs=[mx.stop_gradient(lp), words],
        template=[("Steps", steps)],
        grid=(size * 32, 1, 1),
        threadgroup=(128, 1, 1),
        output_shapes=[(size,), lp.shape],
        output_dtypes=[mx.float32, mx.float32],
    )
    factor = 1 / mx.maximum(1.0, words[:, 0].astype(mx.float32))
    # The Metal kernel computes forward/backward occupancies in log space.
    # Return the true NLL with its analytic gradient through the gathered log probabilities.
    proxy = -mx.sum(lp * mx.stop_gradient(weight), axis=(1, 2))
    return mx.mean((mx.stop_gradient(losses - proxy) + proxy) * factor)


T = 48
LETTERS = "абвгдежзийклмнопрстуфхцчшщъыьэюя"


def keygrid():
    g = {}
    for i, alphabet in enumerate(("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")):
        for k, key in enumerate(alphabet):
            g[key] = [(k / (len(alphabet) - 1) - 0.5) * (7.63 if i == 2 else 10), i - 1]
    g["ъ"] = [6, 0]
    return np.array([g[c] for c in LETTERS], dtype="f")


KEYS = mx.array(keygrid())

extract = mx.fast.metal_kernel(
    name="swipe_feature",
    input_names=["coord", "variation", "gridkeys", "scale"],
    output_names=["result"],
    source=r"""
uint q=thread_position_in_grid.x;
int b=q/Steps,t=q%Steps;
float2 factor=float2(1.f+variation[b*6],1.f+variation[b*6+1]);
float2 add=float2(variation[b*6+2],variation[b*6+3]);
float2 x=float2(coord[q*3],coord[q*3+1])*factor+add;
float2 y=float2(coord[q*3+(t>0?-3:0)],coord[q*3+1+(t>0?-3:0)])*factor+add;
float2 z=float2(coord[q*3+(t+1<Steps?3:0)],coord[q*3+1+(t+1<Steps?3:0)])*factor+add;
float2 a=x-y, v=z-x;
float d=metal::length(a),e=metal::length(v);
float2 u=a/metal::max(.05f,d),w=v/metal::max(.05f,e);
float len=metal::max(.1f,scale[b]);
result[q*48+0]=.2f*x.x;result[q*48+1]=x.y;
result[q*48+2]=a.x*2.f;result[q*48+3]=a.y*2.f;
result[q*48+4]=v.x*2.f;result[q*48+5]=v.y*2.f;
result[q*48+6]=d*2.f;result[q*48+7]=d*(Steps-1)/len;
result[q*48+8]=2.f*t/(Steps-1)-1.f;result[q*48+9]=len*.05f;
result[q*48+10]=u.x;result[q*48+11]=u.y;
result[q*48+12]=w.x;result[q*48+13]=w.y;
result[q*48+14]=e*(Steps-1)/len;result[q*48+15]=metal::dot(u,w);
for(int k=0;k<32;k++){
    float2 delta=x-float2(gridkeys[k*2],gridkeys[k*2+1]);
    result[q*48+16+k]=2.0f*metal::fast::exp(-1.6f*metal::dot(delta,delta));
}
""",
)


def inputs(x, aug, dtype):
    """Expand the half-precision training input to the same 48 local features as the CPU."""
    batch = x.shape[0]
    coord = x[:, : T * 3].view(mx.float16).reshape(batch, T, 3)
    v = coord[:, 1:, :2].astype(mx.float32) - coord[:, :-1, :2].astype(mx.float32)
    distance = mx.sum(mx.sqrt(mx.sum(v * v, axis=2)), axis=1)
    return extract(
        inputs=[coord, aug, KEYS, distance],
        template=[("Steps", T)],
        grid=(batch * T, 1, 1),
        threadgroup=(128, 1, 1),
        output_shapes=[(batch, T, 48)],
        output_dtypes=[dtype],
    )[0]
