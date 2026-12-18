package net.md_5.bungee.protocol;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.md_5.bungee.api.chat.BaseComponent;
import net.md_5.bungee.nbt.Tag;

/**
 * Per protocol version cache mapping encoded chat component bytes to
 * components and vice versa.
 */
final class ComponentCache
{

    private static final long MAX_WEIGHT = Integer.getInteger( "net.md_5.bungee.protocol.component_cache_size", 1 << 19 ); // encoded bytes per version and direction
    // bounds recursion of the length scan, deeper tags fall back to the regular decoder
    private static final int MAX_DEPTH = 512;
    // pre-populated because the encoder also runs for arbitrary handshake versions (outdated client kick)
    private static final Int2ObjectMap<ComponentCache> CACHES = new Int2ObjectOpenHashMap<>();

    static
    {
        for ( int protocolVersion : ProtocolConstants.SUPPORTED_VERSION_IDS )
        {
            CACHES.put( protocolVersion, new ComponentCache() );
        }
    }

    // stored keys must be heap copies, lookups use slices of pooled packet buffers
    private final Cache<ByteBuf, BaseComponent> decoded = CacheBuilder.newBuilder()
            .maximumWeight( MAX_WEIGHT )
            .weigher( (ByteBuf key, BaseComponent value) -> key.readableBytes() )
            .build();
    private final Cache<BaseComponent, byte[]> encoded = CacheBuilder.newBuilder()
            .maximumWeight( MAX_WEIGHT )
            .weigher( (BaseComponent key, byte[] value) -> value.length )
            .build();

    /**
     * Returns a copy of the component previously decoded from the next
     * {@code length} readable bytes and skips those bytes.
     *
     * @param protocolVersion the protocol version of the buffer
     * @param buf the buffer, only advanced on a cache hit
     * @param length the encoded length, -1 if unknown
     * @return a copy of the cached component, or null on a cache miss
     */
    static BaseComponent getDecoded(int protocolVersion, ByteBuf buf, int length)
    {
        ComponentCache cache = CACHES.get( protocolVersion );
        if ( cache == null || length < 0 )
        {
            return null;
        }

        BaseComponent component = cache.decoded.getIfPresent( buf.slice( buf.readerIndex(), length ) );
        if ( component == null )
        {
            return null;
        }

        buf.skipBytes( length );
        // components are mutable, the cached instance must never be handed out
        return component.duplicate();
    }

    /**
     * Caches a component decoded from the bytes between {@code start} and the
     * current reader index.
     *
     * @param protocolVersion the protocol version of the buffer
     * @param buf the buffer the component was decoded from
     * @param start the reader index before decoding
     * @param length the length determined before decoding, -1 if unknown
     * @param component the decoded component, may be null
     */
    static void putDecoded(int protocolVersion, ByteBuf buf, int start, int length, BaseComponent component)
    {
        ComponentCache cache = CACHES.get( protocolVersion );
        // an entry whose bytes differ from the scanned length could never be looked up again
        if ( cache != null && component != null && length >= 0 && buf.readerIndex() - start == length )
        {
            cache.decoded.put( Unpooled.wrappedBuffer( ByteBufUtil.getBytes( buf, start, length ) ), component.duplicate() );
        }
    }

    /**
     * Writes the cached encoding of the component, if present.
     *
     * @param protocolVersion the protocol version of the buffer
     * @param component the component to write, may be null
     * @param buf the buffer to write to
     * @return true if the cached bytes were written
     */
    static boolean writeEncoded(int protocolVersion, BaseComponent component, ByteBuf buf)
    {
        ComponentCache cache = CACHES.get( protocolVersion );
        if ( cache == null || component == null )
        {
            return false;
        }

        byte[] bytes = cache.encoded.getIfPresent( component );
        if ( bytes == null )
        {
            return false;
        }

        buf.writeBytes( bytes );
        return true;
    }

    /**
     * Caches the bytes between {@code start} and the current writer index as
     * the encoding of the component.
     *
     * @param protocolVersion the protocol version of the buffer
     * @param component the encoded component, may be null
     * @param buf the buffer the component was written to
     * @param start the writer index before encoding
     */
    static void putEncoded(int protocolVersion, BaseComponent component, ByteBuf buf, int start)
    {
        ComponentCache cache = CACHES.get( protocolVersion );
        if ( cache != null && component != null )
        {
            // the caller may still mutate its instance, which would corrupt the key
            cache.encoded.put( component.duplicate(), ByteBufUtil.getBytes( buf, start, buf.writerIndex() - start ) );
        }
    }

    /**
     * Determines the length of the length prefixed string at the reader index.
     *
     * @param buf the buffer, its reader index is not modified
     * @param maxLength the maximum string length in characters
     * @return the length in bytes including the prefix, or -1 if unknown
     */
    static int stringLength(ByteBuf buf, int maxLength)
    {
        int start = buf.readerIndex();
        try
        {
            int length = DefinedPacket.readVarInt( buf );
            // a string of at most maxLength bytes can never exceed maxLength characters, longer ones need full validation
            if ( length < 0 || length > maxLength || length > buf.readableBytes() )
            {
                return -1;
            }

            return buf.readerIndex() - start + length;
        } catch ( IndexOutOfBoundsException | OverflowPacketException ex )
        {
            return -1;
        } finally
        {
            buf.readerIndex( start );
        }
    }

    /**
     * Determines the length of the network NBT tag at the reader index
     * without decoding it.
     *
     * @param buf the buffer, its reader index is not modified
     * @return the length in bytes, or -1 if unknown
     */
    static int tagLength(ByteBuf buf)
    {
        int start = buf.readerIndex();
        try
        {
            return ( skipTag( buf, buf.readByte(), 0 ) ) ? buf.readerIndex() - start : -1;
        } catch ( IndexOutOfBoundsException ex )
        {
            return -1;
        } finally
        {
            buf.readerIndex( start );
        }
    }

    private static boolean skipTag(ByteBuf buf, byte type, int depth)
    {
        switch ( type )
        {
            case Tag.BYTE:
                buf.skipBytes( Byte.BYTES );
                return true;
            case Tag.SHORT:
                buf.skipBytes( Short.BYTES );
                return true;
            case Tag.INT:
            case Tag.FLOAT:
                buf.skipBytes( Integer.BYTES );
                return true;
            case Tag.LONG:
            case Tag.DOUBLE:
                buf.skipBytes( Long.BYTES );
                return true;
            case Tag.BYTE_ARRAY:
                return skipArray( buf, Byte.BYTES );
            case Tag.INT_ARRAY:
                return skipArray( buf, Integer.BYTES );
            case Tag.LONG_ARRAY:
                return skipArray( buf, Long.BYTES );
            case Tag.STRING:
                buf.skipBytes( buf.readUnsignedShort() );
                return true;
            case Tag.LIST:
                return depth < MAX_DEPTH && skipList( buf, depth + 1 );
            case Tag.COMPOUND:
                return depth < MAX_DEPTH && skipCompound( buf, depth + 1 );
            default:
                return false;
        }
    }

    private static boolean skipArray(ByteBuf buf, int elementSize)
    {
        int length = buf.readInt();
        if ( length < 0 || (long) length * elementSize > buf.readableBytes() )
        {
            return false;
        }

        buf.skipBytes( length * elementSize );
        return true;
    }

    private static boolean skipList(ByteBuf buf, int depth)
    {
        byte type = buf.readByte();
        int length = buf.readInt();
        // empty-typed lists would loop without consuming bytes
        if ( length < 0 || ( type == Tag.END && length > 0 ) )
        {
            return false;
        }

        for ( int i = 0; i < length; i++ )
        {
            if ( !skipTag( buf, type, depth ) )
            {
                return false;
            }
        }
        return true;
    }

    private static boolean skipCompound(ByteBuf buf, int depth)
    {
        for ( byte type; ( type = buf.readByte() ) != Tag.END; )
        {
            buf.skipBytes( buf.readUnsignedShort() );
            if ( !skipTag( buf, type, depth ) )
            {
                return false;
            }
        }
        return true;
    }
}
