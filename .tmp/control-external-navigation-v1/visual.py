"""Strict opaque 8-bit RGB/RGBA PNG crop; standard library, no device calls."""
import hashlib
import struct
import zlib


def crop(raw, size, rect):
    def need(ok, why):
        if not ok:
            raise ValueError(why)
    need(raw[:8] == b'\x89PNG\r\n\x1a\n', 'png_signature')
    pos, compressed, header, ended, idat_ended = 8, bytearray(), None, False, False
    while pos < len(raw):
        need(pos + 12 <= len(raw), 'png_chunk_truncated')
        n, kind = struct.unpack('>I4s', raw[pos:pos+8]); pos += 8
        need(pos+n+4 <= len(raw), 'png_chunk_size')
        data = raw[pos:pos+n]; crc = struct.unpack('>I', raw[pos+n:pos+n+4])[0]; pos += n+4
        need(zlib.crc32(kind+data) & 0xffffffff == crc, 'png_crc')
        if kind == b'IHDR':
            need(header is None and not compressed and n == 13 and pos == 33, 'png_ihdr')
            header = struct.unpack('>IIBBBBB', data)
            w,h,depth,color,compression,filtering,interlace = header
            need([w,h] == size and 0 < w*h <= 24000000 and depth == 8 and color in (2,6) and (compression,filtering,interlace) == (0,0,0), 'png_format_or_dimensions')
        elif kind == b'IDAT':
            need(header is not None and not ended and not idat_ended, 'png_idat_order')
            compressed.extend(data)
        elif kind == b'IEND':
            need(n == 0 and header is not None and compressed and pos == len(raw), 'png_iend')
            ended = True
        else:
            need(header is not None and kind not in (b'acTL',b'fcTL',b'fdAT') and kind[0] & 32 != 0, 'png_unknown_critical_or_animation')
            if compressed:
                idat_ended = True
    need(ended, 'png_incomplete')
    channels = 3 if header[3] == 2 else 4
    stride = size[0] * channels
    expected = (stride+1)*size[1]
    dec = zlib.decompressobj()
    body = dec.decompress(bytes(compressed), expected+1)
    need(len(body) == expected and dec.eof and not dec.unused_data and not dec.unconsumed_tail, 'png_decompressed_size')
    left,top,right,bottom = rect
    need(0 <= left < right <= size[0] and 0 <= top < bottom <= size[1], 'png_crop')
    previous = bytearray(stride); result = bytearray()
    for y in range(size[1]):
        row = bytearray(body[y*(stride+1)+1:(y+1)*(stride+1)])
        filt = body[y*(stride+1)]
        need(0 <= filt <= 4, 'png_filter')
        for x in range(stride) if filt else ():
            a = row[x-channels] if x >= channels else 0
            b = previous[x]; c = previous[x-channels] if x >= channels else 0
            if filt == 1: predictor = a
            elif filt == 2: predictor = b
            elif filt == 3: predictor = (a+b)//2
            elif filt == 4:
                p = a+b-c; pa,pb,pc = abs(p-a),abs(p-b),abs(p-c)
                predictor = a if pa <= pb and pa <= pc else b if pb <= pc else c
            else: predictor = 0
            row[x] = (row[x] + predictor) & 255
        if top <= y < bottom:
            if channels == 3:
                result.extend(row[left*3:right*3])
            else:
                need(all(a == 255 for a in row[left*4+3:right*4:4]), 'png_nonopaque_content')
                rgb=bytearray((right-left)*3)
                for channel in range(3):
                    rgb[channel::3]=row[left*4+channel:right*4:4]
                result.extend(rgb)
        previous = row
    return hashlib.sha256(result).hexdigest()
